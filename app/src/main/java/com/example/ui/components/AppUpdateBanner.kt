package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.core.AppUpdateInfo
import com.example.core.AppUpdateUiState
import com.example.data.download.formatBytes
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandVividViolet
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.io.File

private val UpdateAccentIndigo = Color(0xFF6C5CE7)
private val UpdateAccentViolet = Color(0xFF8B5CF6)

/**
 * Sleek dismissible Midnight Glass banner shown at the top of Home when a newer GitHub Release APK exists.
 */
@Composable
fun HomeAppUpdateBanner(
    updateState: AppUpdateUiState,
    onUpdateNow: (AppUpdateInfo) -> Unit,
    onInstallApk: (File) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shouldShow = when (updateState) {
        is AppUpdateUiState.Available -> !updateState.isDismissedOnHome
        is AppUpdateUiState.Downloading -> true
        is AppUpdateUiState.ReadyToInstall -> true
        is AppUpdateUiState.Error -> updateState.update != null
        else -> false
    }
    if (!shouldShow) return

    val info = when (updateState) {
        is AppUpdateUiState.Available -> updateState.update
        is AppUpdateUiState.Downloading -> updateState.update
        is AppUpdateUiState.ReadyToInstall -> updateState.update
        is AppUpdateUiState.Error -> updateState.update
        else -> null
    } ?: return

    MidnightGlassSurface(
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_app_update_banner"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        listOf(
                            UpdateAccentIndigo.copy(alpha = 0.22f),
                            UpdateAccentViolet.copy(alpha = 0.12f),
                            Color(0xFF0E0E1A).copy(alpha = 0.85f),
                        ),
                    ),
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(listOf(UpdateAccentIndigo, UpdateAccentViolet)),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = OmniIcons.Download,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(19.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.update_banner_title, info.tagName),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = info.releaseNotes.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
                            ?: info.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (updateState !is AppUpdateUiState.Downloading) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("home_update_banner_dismiss"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.update_banner_dismiss_cd),
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            when (updateState) {
                is AppUpdateUiState.Available -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (info.apkSizeBytes > 0L) {
                                "APK • ${formatBytes(info.apkSizeBytes)}"
                            } else {
                                "Direct GitHub Release"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted,
                        )
                        Button(
                            onClick = { onUpdateNow(info) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = UpdateAccentIndigo,
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("home_update_now_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.update_banner_action_now),
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }

                is AppUpdateUiState.Downloading -> {
                    val percent = (updateState.progress * 100f).toInt().coerceIn(0, 100)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.update_banner_downloading, percent),
                                style = MaterialTheme.typography.labelMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (updateState.totalBytes > 0L) {
                                Text(
                                    text = "${formatBytes(updateState.downloadedBytes)} / ${formatBytes(updateState.totalBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary,
                                )
                            }
                        }
                        LinearProgressIndicator(
                            progress = { updateState.progress.coerceIn(0f, 1f) },
                            color = UpdateAccentViolet,
                            trackColor = Color.White.copy(alpha = 0.14f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp)),
                        )
                    }
                }

                is AppUpdateUiState.ReadyToInstall -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (updateState.needsUnknownSourcesPermission) {
                                "Enable \"Install unknown apps\" to continue."
                            } else {
                                "Download ready to install."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { onInstallApk(updateState.apkFile) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = UpdateAccentIndigo,
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("home_install_apk_button"),
                        ) {
                            Text(
                                text = if (updateState.needsUnknownSourcesPermission) {
                                    stringResource(R.string.update_banner_action_permission)
                                } else {
                                    stringResource(R.string.update_banner_action_install)
                                },
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }

                is AppUpdateUiState.Error -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = updateState.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = { onUpdateNow(info) },
                            border = BorderStroke(1.dp, UpdateAccentViolet.copy(alpha = 0.7f)),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("Retry", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                else -> Unit
            }
        }
    }
}

/**
 * Interactive App Updates card for Settings -> About OmniStream.
 */
@Composable
fun SettingsAppUpdateCard(
    updateState: AppUpdateUiState,
    onCheckForUpdates: () -> Unit,
    onUpdateNow: (AppUpdateInfo) -> Unit,
    onInstallApk: (File) -> Unit,
    modifier: Modifier = Modifier,
) {
    MidnightGlassSurface(
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_app_update_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "App Updates",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                )
                Surface(
                    color = UpdateAccentIndigo.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        text = "v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelSmall,
                        color = BrandVividViolet,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            when (updateState) {
                AppUpdateUiState.Idle -> {
                    Text(
                        text = "Checks GitHub Releases over Encrypted DNS for newer OmniStream APK builds.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }

                AppUpdateUiState.Checking -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = UpdateAccentViolet,
                        )
                        Text(
                            text = stringResource(R.string.settings_checking_updates),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                }

                is AppUpdateUiState.UpToDate -> {
                    Text(
                        text = stringResource(R.string.settings_up_to_date, updateState.currentVersion),
                        style = MaterialTheme.typography.bodySmall,
                        color = BrandElectricBlue,
                    )
                }

                is AppUpdateUiState.Available -> {
                    Text(
                        text = stringResource(R.string.update_banner_title, updateState.update.tagName),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = UpdateAccentViolet,
                    )
                    Text(
                        text = updateState.update.releaseNotes,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Button(
                        onClick = { onUpdateNow(updateState.update) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = UpdateAccentIndigo,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("settings_update_now_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.update_banner_action_now),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                is AppUpdateUiState.Downloading -> {
                    val pct = (updateState.progress * 100f).toInt().coerceIn(0, 100)
                    Text(
                        text = stringResource(R.string.update_banner_downloading, pct),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary,
                    )
                    LinearProgressIndicator(
                        progress = { updateState.progress.coerceIn(0f, 1f) },
                        color = UpdateAccentViolet,
                        trackColor = Color.White.copy(alpha = 0.14f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp)),
                    )
                }

                is AppUpdateUiState.ReadyToInstall -> {
                    Text(
                        text = "OmniStream ${updateState.update.tagName} is downloaded and ready to install.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                    Button(
                        onClick = { onInstallApk(updateState.apkFile) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = UpdateAccentIndigo,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("settings_install_apk_button"),
                    ) {
                        Text(
                            text = if (updateState.needsUnknownSourcesPermission) {
                                stringResource(R.string.update_banner_action_permission)
                            } else {
                                stringResource(R.string.update_banner_action_install)
                            },
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                is AppUpdateUiState.Error -> {
                    Text(
                        text = updateState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (updateState !is AppUpdateUiState.Downloading) {
                OutlinedButton(
                    onClick = onCheckForUpdates,
                    enabled = updateState !is AppUpdateUiState.Checking,
                    border = BorderStroke(1.dp, UpdateAccentViolet.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_check_updates_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        tint = UpdateAccentViolet,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = stringResource(R.string.settings_check_for_updates),
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
