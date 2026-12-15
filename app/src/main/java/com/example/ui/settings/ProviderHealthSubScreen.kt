package com.example.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.anime.data.remote.config.ProviderConfigSource
import com.example.data.remote.provider.ProviderHealthCategory
import com.example.data.remote.provider.ProviderHealthCheckItem
import com.example.data.remote.provider.ProviderHealthDiagnosticsService
import com.example.data.remote.provider.ProviderHealthItemStatus
import com.example.data.remote.provider.ProviderHealthReport
import com.example.data.remote.provider.ProviderStreamResolutionRow
import com.example.data.remote.provider.StreamResolutionDiagnosticReport
import com.example.ui.components.MidnightGlassSurface
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandVividViolet
import com.example.ui.theme.HairlineDivider
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val StatusHealthyColor = Color(0xFF22C55E)
private val StatusDegradedColor = Color(0xFFF59E0B)
private val StatusOfflineColor = Color(0xFFEF4444)
private val StatusNeedsDomainColor = Color(0xFFA78BFA)
private val StatusDisabledColor = Color(0xFF94A3B8)
private val StatusBlockedColor = Color(0xFFF43F5E)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProviderHealthSubScreen(
    state: SettingsUiState,
    onRunHealthCheck: (forceRefreshConfig: Boolean) -> Unit,
    onRunStreamResolutionTest: () -> Unit = {},
    onRefreshRemoteConfig: () -> Unit,
    onSaveProvidersConfigUrl: (String) -> Unit,
    onResetProvidersConfigUrl: () -> Unit,
    onAddCustomJsPluginRepo: (String) -> Unit = {},
    onRemoveCustomJsPluginRepo: (String) -> Unit = {},
    onToggleJsPluginEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onDiagnosticLogCopied: (String) -> Unit = {},
) {
    val health = state.providerHealth
    val report = health.report
    val clipboardManager = LocalClipboardManager.current
    val copiedToastMessage = stringResource(R.string.provider_health_log_copied)
    var customConfigUrl by remember(health.providersConfigUrlOverride) {
        mutableStateOf(health.providersConfigUrlOverride)
    }
    var showUrlEditor by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (health.report == null && !health.isRunningCheck) {
            onRunHealthCheck(false)
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_sub_provider_health"),
    ) {
        // 1. Remote Config Overview & Actions
        item(key = "provider_health_config_card") {
            MidnightGlassSurface(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("provider_health_config_card"),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.provider_health_remote_config_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                        )
                        ConfigSourcePill(source = health.configSource)
                    }

                    val updatedLabel = health.updatedAt.takeIf { it.isNotBlank() } ?: "Bundled"
                    val syncedLabel = formatSyncTimestamp(health.lastSyncedAtMs)
                    Text(
                        text = "Schema v${health.schemaVersion} • Updated $updatedLabel • Last sync: $syncedLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )

                    if (health.activeProvidersConfigUrl.isNotBlank()) {
                        Text(
                            text = health.activeProvidersConfigUrl,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { onRunHealthCheck(false) },
                            enabled = !health.isRunningCheck,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BrandVividViolet,
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("provider_health_run_button"),
                        ) {
                            if (health.isRunningCheck && !health.isRefreshingConfig) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.provider_health_checking))
                            } else {
                                Text(stringResource(R.string.provider_health_run_check))
                            }
                        }

                        OutlinedButton(
                            onClick = onRefreshRemoteConfig,
                            enabled = !health.isRefreshingConfig && !health.isRunningCheck,
                            border = BorderStroke(1.dp, BrandElectricBlue.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("provider_health_refresh_config_button"),
                        ) {
                            if (health.isRefreshingConfig) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = BrandElectricBlue,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.provider_health_syncing), color = TextPrimary)
                            } else {
                                Text(stringResource(R.string.provider_health_refresh_config), color = TextPrimary)
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onRunStreamResolutionTest,
                        enabled = !health.isRunningStreamTest && !health.isRefreshingConfig,
                        border = BorderStroke(1.dp, BrandVividViolet.copy(alpha = 0.7f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("provider_health_test_stream_resolution_button"),
                    ) {
                        if (health.isRunningStreamTest) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = BrandVividViolet,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.provider_health_testing_streams),
                                color = TextPrimary,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.provider_health_test_stream_resolution),
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    TextButton(
                        onClick = { showUrlEditor = !showUrlEditor },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("provider_health_toggle_url_editor"),
                    ) {
                        Text(
                            text = if (showUrlEditor) {
                                stringResource(R.string.provider_health_hide_custom_url)
                            } else {
                                stringResource(R.string.provider_health_edit_custom_url)
                            },
                            color = BrandElectricBlue,
                        )
                    }

                    if (showUrlEditor) {
                        OutlinedTextField(
                            value = customConfigUrl,
                            onValueChange = { customConfigUrl = it },
                            label = { Text(stringResource(R.string.provider_health_custom_url_label)) },
                            placeholder = { Text("https://raw.githubusercontent.com/<user>/<repo>/main/providers.json") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("provider_health_config_url_input"),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onSaveProvidersConfigUrl(customConfigUrl) },
                                colors = ButtonDefaults.buttonColors(containerColor = BrandVividViolet),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("provider_health_save_url_button"),
                            ) {
                                Text(stringResource(R.string.provider_health_save_url))
                            }
                            OutlinedButton(
                                onClick = {
                                    customConfigUrl = ""
                                    onResetProvidersConfigUrl()
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("provider_health_reset_url_button"),
                            ) {
                                Text(stringResource(R.string.provider_health_reset_url), color = TextSecondary)
                            }
                        }
                    }
                }
            }
        }

        // 1b. Live Stream Resolution Diagnostic Results
        health.streamResolutionReport?.let { streamReport ->
            item(key = "provider_health_stream_resolution_results") {
                StreamResolutionResultsCard(
                    report = streamReport,
                    onCopyLog = {
                        val text = ProviderHealthDiagnosticsService.formatFullDiagnosticLog(
                            healthReport = health.report,
                            streamReport = streamReport,
                        )
                        clipboardManager.setText(AnnotatedString(text))
                        onDiagnosticLogCopied(copiedToastMessage)
                    },
                )
            }
        }

        // 1c. On-Device Nuvio JS Scraper Plugins & Repositories
        item(key = "provider_health_js_plugins_management") {
            JsPluginsManagementCard(
                repos = health.jsPluginRepos,
                plugins = health.jsPlugins,
                isAddingRepo = health.isAddingJsPluginRepo,
                onAddCustomRepoUrl = onAddCustomJsPluginRepo,
                onRemoveCustomRepoUrl = onRemoveCustomJsPluginRepo,
                onTogglePluginEnabled = onToggleJsPluginEnabled,
            )
        }

        // 2. Live Summary Metrics
        if (report != null) {
            item(key = "provider_health_summary_metrics") {
                ProviderHealthSummaryStrip(report = report)
            }

            // 3. Grouped Health Categories
            ProviderHealthCategory.entries.forEach { category ->
                val categoryItems = report.items.filter { it.category == category }
                if (categoryItems.isNotEmpty()) {
                    item(key = "provider_health_category_${category.name}") {
                        ProviderHealthCategoryCard(
                            category = category,
                            items = categoryItems,
                        )
                    }
                }
            }

            // 4. Active Blocklist & Filter Rules
            item(key = "provider_health_filters_card") {
                ActiveBlocklistRulesCard(report = report)
            }
        } else if (health.isRunningCheck) {
            item(key = "provider_health_loading") {
                MidnightGlassSurface(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp,
                            color = BrandVividViolet,
                        )
                        Column {
                            Text(
                                text = stringResource(R.string.provider_health_probing_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary,
                            )
                            Text(
                                text = stringResource(R.string.provider_health_probing_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigSourcePill(source: ProviderConfigSource) {
    val (label, color) = when (source) {
        ProviderConfigSource.REMOTE_CONFIG -> "GitHub Remote" to StatusHealthyColor
        ProviderConfigSource.DEVELOPER_OVERRIDE -> "Custom Override" to BrandElectricBlue
        ProviderConfigSource.BUNDLED_ASSET -> "Bundled Fallback" to StatusDegradedColor
        ProviderConfigSource.COMPILED_DEFAULT -> "Compiled Default" to StatusDisabledColor
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = color,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun ProviderHealthSummaryStrip(report: ProviderHealthReport) {
    MidnightGlassSurface(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("provider_health_summary_strip"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            MetricCountCell(label = "Online", count = report.healthyCount, color = StatusHealthyColor)
            MetricCountCell(label = "Offline", count = report.offlineCount, color = StatusOfflineColor)
            MetricCountCell(label = "Inactive", count = report.inactiveOrPlaceholderCount, color = StatusNeedsDomainColor)
            MetricCountCell(label = "Blocked", count = report.blockedCount, color = StatusBlockedColor)
        }
    }
}

@Composable
private fun MetricCountCell(
    label: String,
    count: Int,
    color: Color,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = color,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
        )
    }
}

@Composable
private fun ProviderHealthCategoryCard(
    category: ProviderHealthCategory,
    items: List<ProviderHealthCheckItem>,
) {
    MidnightGlassSurface(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("provider_health_section_${category.name.lowercase()}"),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = category.displayTitle,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                modifier = Modifier.padding(bottom = 10.dp),
            )
            items.forEachIndexed { index, item ->
                ProviderHealthItemRow(item = item)
                if (index < items.lastIndex) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = HairlineDivider,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderHealthItemRow(item: ProviderHealthCheckItem) {
    val (statusLabel, statusColor) = when (item.status) {
        ProviderHealthItemStatus.HEALTHY -> (item.latencyMs?.let { "${it}ms" } ?: "Online") to StatusHealthyColor
        ProviderHealthItemStatus.DEGRADED -> (item.latencyMs?.let { "Slow ${it}ms" } ?: "Slow") to StatusDegradedColor
        ProviderHealthItemStatus.OFFLINE -> "Offline" to StatusOfflineColor
        ProviderHealthItemStatus.NEEDS_DOMAIN -> "Needs Domain" to StatusNeedsDomainColor
        ProviderHealthItemStatus.DISABLED -> "Disabled" to StatusDisabledColor
        ProviderHealthItemStatus.BLOCKED -> "Blocked" to StatusBlockedColor
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("provider_health_item_${item.id}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                item.priority?.let { priority ->
                    Text(
                        text = "P$priority",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted,
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = statusColor.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f)),
            ) {
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = statusColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }

        val metaParts = buildList {
            if (item.roles.isNotEmpty()) add("roles: ${item.roles.joinToString(", ")}")
            if (!item.adapter.isNullOrBlank()) add("adapter: ${item.adapter}")
            if (item.languages.isNotEmpty()) add("lang: ${item.languages.joinToString(", ")}")
            if (item.isUserAdded) add("User Addon")
        }
        if (metaParts.isNotEmpty()) {
            Text(
                text = metaParts.joinToString(" • "),
                style = MaterialTheme.typography.labelSmall,
                color = BrandElectricBlue.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Text(
            text = item.detail,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )

        val hostPreview = extractHostPreview(item.url)
        if (hostPreview.isNotBlank()) {
            Text(
                text = hostPreview,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveBlocklistRulesCard(report: ProviderHealthReport) {
    MidnightGlassSurface(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("provider_health_filters_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.provider_health_blocklist_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
            )
            Text(
                text = "Enforced dynamically from providers.json before streams reach the player.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )

            FilterChipGroup(
                label = "Blocked Addon IDs (${report.filters.blockedAddonIds.size})",
                values = report.filters.blockedAddonIds,
                chipColor = StatusBlockedColor,
            )
            FilterChipGroup(
                label = "Blocked Host Keywords (${report.filters.blockedHostKeywords.size})",
                values = report.filters.blockedHostKeywords,
                chipColor = StatusDegradedColor,
            )
            FilterChipGroup(
                label = "Blocked Stream Titles (${report.filters.blockedTitleKeywords.size})",
                values = report.filters.blockedTitleKeywords,
                chipColor = StatusNeedsDomainColor,
            )

            HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)

            Text(
                text = "Guards: Min Episode ${report.defaults.minEpisodeDurationSec}s • " +
                    "Min Movie ${report.defaults.minMovieDurationSec}s • " +
                    "Probe Timeout ${report.defaults.probeTimeoutMs / 1000}s • " +
                    "DoH ${report.activeDohPreset}",
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterChipGroup(
    label: String,
    values: List<String>,
    chipColor: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimary,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            values.forEach { value ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = chipColor.copy(alpha = 0.14f),
                    border = BorderStroke(0.8.dp, chipColor.copy(alpha = 0.35f)),
                ) {
                    Text(
                        text = value,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

private fun extractHostPreview(rawUrl: String): String {
    if (rawUrl.isBlank()) return ""
    return runCatching { URI(rawUrl).host?.takeIf { it.isNotBlank() } }.getOrNull() ?: rawUrl
}

private fun formatSyncTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return "Not synced yet"
    return runCatching {
        SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(epochMs))
    }.getOrDefault("Synced")
}

@Composable
internal fun AdvancedRemoteProvidersAndHealthCard(
    state: SettingsUiState,
    onRefreshProviders: () -> Unit,
    onRunHealthPing: () -> Unit,
    onRunStreamResolutionTest: () -> Unit = {},
    onSaveCustomUrl: (String) -> Unit,
    onResetToDefaultUrl: () -> Unit,
    onDiagnosticLogCopied: (String) -> Unit = {},
) {
    val health = state.providerHealth
    val clipboardManager = LocalClipboardManager.current
    val copiedToastMessage = stringResource(R.string.provider_health_log_copied)
    var customUrlInput by remember(health.providersConfigUrlOverride) {
        mutableStateOf(health.providersConfigUrlOverride)
    }

    SettingsGlassCard(title = stringResource(R.string.provider_health_remote_config_title)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Last sync: ${formatSyncTimestamp(health.lastSyncedAtMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                modifier = Modifier.weight(1f),
            )
            ConfigSourcePill(source = health.configSource)
        }

        if (health.activeProvidersConfigUrl.isNotBlank()) {
            Text(
                text = health.activeProvidersConfigUrl,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        OutlinedTextField(
            value = customUrlInput,
            onValueChange = { customUrlInput = it },
            label = { Text(stringResource(R.string.settings_custom_providers_url_label)) },
            placeholder = { Text("https://raw.githubusercontent.com/Darshankale07/Omnistream-2/main/providers.json") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("advanced_custom_providers_url_input"),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { onSaveCustomUrl(customUrlInput) },
                enabled = !health.isRefreshingConfig,
                colors = ButtonDefaults.buttonColors(containerColor = BrandElectricBlue, contentColor = Color.White),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("advanced_save_providers_url_button"),
            ) {
                Text(stringResource(R.string.provider_health_save_url), fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = {
                    customUrlInput = ""
                    onResetToDefaultUrl()
                },
                enabled = !health.isRefreshingConfig,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("advanced_reset_providers_url_button"),
            ) {
                Text(stringResource(R.string.settings_reset_to_default), color = TextSecondary)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onRefreshProviders,
                enabled = !health.isRefreshingConfig && !health.isRunningCheck,
                colors = ButtonDefaults.buttonColors(containerColor = BrandVividViolet, contentColor = Color.White),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("advanced_refresh_providers_button"),
            ) {
                if (health.isRefreshingConfig) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.provider_health_syncing))
                } else {
                    Text(stringResource(R.string.settings_refresh_providers), fontWeight = FontWeight.Bold)
                }
            }
            OutlinedButton(
                onClick = onRunHealthPing,
                enabled = !health.isRunningCheck,
                border = BorderStroke(1.dp, BrandElectricBlue.copy(alpha = 0.6f)),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("advanced_ping_providers_button"),
            ) {
                if (health.isRunningCheck) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = BrandElectricBlue)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.provider_health_checking), color = TextPrimary)
                } else {
                    Text(stringResource(R.string.more_row_provider_health), color = TextPrimary)
                }
            }
        }

        OutlinedButton(
            onClick = onRunStreamResolutionTest,
            enabled = !health.isRunningStreamTest && !health.isRefreshingConfig,
            border = BorderStroke(1.dp, BrandVividViolet.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("advanced_test_stream_resolution_button"),
        ) {
            if (health.isRunningStreamTest) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = BrandVividViolet)
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.provider_health_testing_streams), color = TextPrimary)
            } else {
                Text(
                    text = stringResource(R.string.provider_health_test_stream_resolution),
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        health.streamResolutionReport?.let { streamReport ->
            HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
            StreamResolutionResultsList(
                report = streamReport,
                scrollable = true,
                onCopyLog = {
                    val text = ProviderHealthDiagnosticsService.formatFullDiagnosticLog(
                        healthReport = health.report,
                        streamReport = streamReport,
                    )
                    clipboardManager.setText(AnnotatedString(text))
                    onDiagnosticLogCopied(copiedToastMessage)
                },
                modifier = Modifier.testTag("advanced_stream_resolution_results"),
            )
        }

        val providerItems = health.report?.providerItems.orEmpty()
        if (providerItems.isNotEmpty()) {
            HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
            Text(
                text = stringResource(R.string.more_row_provider_health),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("advanced_provider_health_list"),
            ) {
                providerItems.forEach { item ->
                    CompactProviderHealthRow(item = item)
                }
            }
            if (health.streamResolutionReport == null) {
                OutlinedButton(
                    onClick = {
                        val text = ProviderHealthDiagnosticsService.formatFullDiagnosticLog(
                            healthReport = health.report,
                            streamReport = null,
                        )
                        clipboardManager.setText(AnnotatedString(text))
                        onDiagnosticLogCopied(copiedToastMessage)
                    },
                    border = BorderStroke(1.dp, BrandElectricBlue.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("provider_health_copy_log_button"),
                ) {
                    Text(
                        text = stringResource(R.string.provider_health_copy_log),
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamResolutionResultsCard(
    report: StreamResolutionDiagnosticReport,
    onCopyLog: () -> Unit,
) {
    MidnightGlassSurface(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("provider_health_stream_resolution_results"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StreamResolutionResultsList(
                report = report,
                scrollable = true,
                onCopyLog = onCopyLog,
            )
        }
    }
}

@Composable
private fun StreamResolutionResultsList(
    report: StreamResolutionDiagnosticReport,
    scrollable: Boolean = false,
    onCopyLog: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val summaryColor = when {
        report.totalVerifiedPlayable > 0 -> StatusHealthyColor
        report.totalRawCandidates > 0 -> StatusDegradedColor
        else -> StatusOfflineColor
    }
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.provider_health_stream_results_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = summaryColor.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, summaryColor.copy(alpha = 0.45f)),
            ) {
                Text(
                    text = "${report.passingProviderCount}/${report.rows.size} OK • ${report.totalVerifiedPlayable} Playable",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = summaryColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        Text(
            text = "Tested: ${report.testQuerySummary}",
            style = MaterialTheme.typography.labelSmall,
            color = TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        val rowsModifier = if (scrollable && report.rows.size > 4) {
            Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState())
                .testTag("provider_health_breakdown_scroll")
        } else {
            Modifier
                .fillMaxWidth()
                .testTag("provider_health_breakdown_scroll")
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = rowsModifier,
        ) {
            report.rows.forEachIndexed { index, row ->
                StreamResolutionProviderRow(row = row)
                if (index < report.rows.lastIndex) {
                    HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
                }
            }
        }

        OutlinedButton(
            onClick = onCopyLog,
            border = BorderStroke(1.dp, BrandElectricBlue.copy(alpha = 0.65f)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("provider_health_copy_log_button"),
        ) {
            Text(
                text = stringResource(R.string.provider_health_copy_log),
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun StreamResolutionProviderRow(row: ProviderStreamResolutionRow) {
    val badge = row.statusBadge
    val badgeColor = when (badge) {
        "OK" -> StatusHealthyColor
        "Timeout" -> StatusDegradedColor
        "403", "Blocked" -> StatusBlockedColor
        "JS Error" -> StatusOfflineColor
        "Disabled" -> StatusDisabledColor
        else -> StatusOfflineColor
    }
    Column(
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("stream_resolution_row_${row.providerId}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = row.providerName,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "${row.latencyMs}ms",
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = badgeColor.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
                modifier = Modifier.testTag("stream_resolution_badge_${row.providerId}"),
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = badgeColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        Text(
            text = row.oneLineReason,
            style = MaterialTheme.typography.bodySmall,
            color = if (badge == "OK") StatusHealthyColor else TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val snippet = row.errorDetailSnippet?.takeIf { it.isNotBlank() && it != row.oneLineReason }
        if (snippet != null && !snippet.startsWith("console:", ignoreCase = true)) {
            Text(
                text = snippet,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (row.verifiedPlayableCount == 0 && row.consoleLogs.isNotEmpty()) {
            row.consoleLogs.takeLast(3).forEach { logLine ->
                Text(
                    text = "console: $logLine",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CompactProviderHealthRow(item: ProviderHealthCheckItem) {
    val badgeColor = when (item.status) {
        ProviderHealthItemStatus.HEALTHY -> StatusHealthyColor
        ProviderHealthItemStatus.DEGRADED -> StatusDegradedColor
        ProviderHealthItemStatus.OFFLINE -> StatusOfflineColor
        ProviderHealthItemStatus.NEEDS_DOMAIN -> StatusNeedsDomainColor
        ProviderHealthItemStatus.DISABLED -> StatusDisabledColor
        ProviderHealthItemStatus.BLOCKED -> StatusBlockedColor
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("compact_health_row_${item.id}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val latencyText = item.latencyMs?.let { "${it}ms" } ?: item.detail
            Text(
                text = latencyText,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = badgeColor.copy(alpha = 0.16f),
            border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
        ) {
            val badgeLabel = if (item.compactStatusBadge == "OK" && item.latencyMs != null) {
                "OK • ${item.latencyMs}ms"
            } else {
                item.compactStatusBadge
            }
            Text(
                text = badgeLabel,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = badgeColor,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

