package com.example.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.remote.provider.jsplugin.JsPluginRepoStatus
import com.example.data.remote.provider.jsplugin.LoadedJsPluginInfo
import com.example.ui.components.MidnightGlassSurface
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandVividViolet
import com.example.ui.theme.HairlineDivider
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

private val PluginOkColor = Color(0xFF22C55E)
private val PluginErrorColor = Color(0xFFEF4444)

/**
 * Midnight Glass management card for on-device Nuvio-compatible JS Scraper Plugin Repositories
 * and per-plugin enable/disable toggles inside Settings -> Provider Health / Advanced.
 */
@Composable
internal fun JsPluginsManagementCard(
    repos: List<JsPluginRepoStatus>,
    plugins: List<LoadedJsPluginInfo>,
    isAddingRepo: Boolean,
    onAddCustomRepoUrl: (String) -> Unit,
    onRemoveCustomRepoUrl: (String) -> Unit,
    onTogglePluginEnabled: (qualifiedPluginId: String, enabled: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var repoUrlInput by remember { mutableStateOf("") }
    var expandedPlugins by remember { mutableStateOf(false) }

    MidnightGlassSurface(
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("provider_health_js_plugins_card"),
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
                    text = stringResource(R.string.provider_health_js_plugins_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                val activeCount = plugins.count { it.isActive }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = BrandVividViolet.copy(alpha = 0.18f),
                    border = BorderStroke(1.dp, BrandVividViolet.copy(alpha = 0.5f)),
                ) {
                    Text(
                        text = "$activeCount / ${plugins.size} Active",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            Text(
                text = stringResource(R.string.provider_health_js_plugins_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )

            // Loaded JS Plugin Repositories
            if (repos.isNotEmpty()) {
                repos.forEachIndexed { idx, repo ->
                    JsPluginRepoRow(
                        repo = repo,
                        onRemove = if (repo.isUserAdded) {
                            { onRemoveCustomRepoUrl(repo.manifestUrl) }
                        } else {
                            null
                        },
                    )
                    if (idx < repos.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
                    }
                }
            }

            // Add custom JS plugin repository URL
            OutlinedTextField(
                value = repoUrlInput,
                onValueChange = { repoUrlInput = it },
                label = { Text(stringResource(R.string.provider_health_add_js_repo_label)) },
                placeholder = { Text("https://raw.githubusercontent.com/<user>/<repo>/main/manifest.json") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("js_plugin_repo_url_input"),
            )
            Button(
                onClick = {
                    val trimmed = repoUrlInput.trim()
                    if (trimmed.isNotEmpty()) {
                        onAddCustomRepoUrl(trimmed)
                        repoUrlInput = ""
                    }
                },
                enabled = !isAddingRepo && repoUrlInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BrandVividViolet,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("js_plugin_repo_add_button"),
            ) {
                if (isAddingRepo) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Color.White,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.provider_health_syncing))
                } else {
                    Text(
                        text = stringResource(R.string.provider_health_add_js_repo_button),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Individual JS Plugin Switches
            if (plugins.isNotEmpty()) {
                HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
                val visiblePlugins = if (expandedPlugins) plugins else plugins.take(8)
                visiblePlugins.forEachIndexed { idx, pluginInfo ->
                    JsPluginToggleRow(
                        pluginInfo = pluginInfo,
                        onToggle = { enabled ->
                            onTogglePluginEnabled(pluginInfo.descriptor.qualifiedId, enabled)
                        },
                    )
                    if (idx < visiblePlugins.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp, color = HairlineDivider)
                    }
                }
                if (plugins.size > 8) {
                    TextButton(
                        onClick = { expandedPlugins = !expandedPlugins },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("js_plugins_toggle_expand_button"),
                    ) {
                        Text(
                            text = if (expandedPlugins) {
                                stringResource(R.string.provider_health_show_fewer_plugins)
                            } else {
                                stringResource(R.string.provider_health_show_all_plugins, plugins.size)
                            },
                            color = BrandElectricBlue,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun JsPluginRepoRow(
    repo: JsPluginRepoStatus,
    onRemove: (() -> Unit)?,
) {
    val badgeColor = if (repo.isLoaded) PluginOkColor else PluginErrorColor
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("js_plugin_repo_row_${repo.repoId}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = repo.displayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (repo.isLoaded) {
                    "${repo.enabledPluginCount}/${repo.pluginCount} plugins active"
                } else {
                    repo.errorMessage ?: "Manifest unavailable"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (repo.isLoaded) TextSecondary else PluginErrorColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = badgeColor.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
            ) {
                Text(
                    text = if (repo.isLoaded) "Loaded" else "Error",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = badgeColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            if (onRemove != null) {
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("js_plugin_repo_remove_${repo.repoId}"),
                ) {
                    Text(
                        text = stringResource(R.string.provider_health_remove_js_repo),
                        color = PluginErrorColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun JsPluginToggleRow(
    pluginInfo: LoadedJsPluginInfo,
    onToggle: (Boolean) -> Unit,
) {
    val desc = pluginInfo.descriptor
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("js_plugin_row_${desc.id}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = desc.name,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildList {
                add(desc.repoName)
                if (desc.supportedTypes.isNotEmpty()) add(desc.supportedTypes.joinToString("/"))
                if (desc.contentLanguages.isNotEmpty()) add(desc.contentLanguages.joinToString(","))
                if (pluginInfo.isScriptCached) add("Cached")
            }.joinToString(" • ")
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = pluginInfo.isEnabledByUser,
            onCheckedChange = onToggle,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = BrandVividViolet,
            ),
            modifier = Modifier.testTag("js_plugin_toggle_${desc.id}"),
        )
    }
}
