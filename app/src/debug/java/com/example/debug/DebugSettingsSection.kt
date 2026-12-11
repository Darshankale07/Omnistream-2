package com.example.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.BuildConfig

/**
 * Debug-only diagnostics card compiled strictly into the debug source set.
 * Excluded completely from release builds via src/release/java/com/example/debug/.
 */
@Composable
fun DebugSettingsSection(
    cachedItemCount: Int,
    watchlistCount: Int,
    historyCount: Int,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("debug_diagnostics_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Debug Diagnostics (Excluded in Release)",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.secondary,
            )
            DebugRow("Build Type", BuildConfig.BUILD_TYPE)
            DebugRow("Application ID", BuildConfig.APPLICATION_ID)
            DebugRow("Cached Home Rows", cachedItemCount.toString())
            DebugRow("Watchlist Entries", watchlistCount.toString())
            DebugRow("History Entries", historyCount.toString())
        }
    }
}

@Composable
private fun DebugRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
