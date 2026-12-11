package com.example.ui.player

import android.graphics.Color as AndroidColor
import android.util.TypedValue
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.example.R

enum class SubtitleSizeOption(
    val label: String,
    val textSizeSp: Float,
) {
    SMALL("Small", 14f),
    MEDIUM("Medium", 18f),
    LARGE("Large", 22f),
    EXTRA_LARGE("XL", 26f);

    companion object {
        fun fromNameOrDefault(raw: String?): SubtitleSizeOption =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MEDIUM
    }
}

enum class SubtitleColorOption(
    val label: String,
    val argbColor: Int,
) {
    WHITE("White", 0xFFFFFFFF.toInt()),
    YELLOW("Yellow", 0xFFFFEB3B.toInt()),
    CYAN("Cyan", 0xFF4DD0E1.toInt()),
    GREEN("Green", 0xFF81C784.toInt());

    companion object {
        fun fromNameOrDefault(raw: String?): SubtitleColorOption =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: WHITE
    }
}

enum class SubtitleBgOpacityOption(
    val label: String,
    val argbBackgroundColor: Int,
) {
    TRANSPARENT("None", 0x00000000),
    LOW("25%", 0x40000000),
    MEDIUM("60%", 0x99000000.toInt()),
    HIGH("85%", 0xD9000000.toInt());

    companion object {
        fun fromNameOrDefault(raw: String?): SubtitleBgOpacityOption =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MEDIUM
    }
}

data class SubtitleStylePreferences(
    val size: SubtitleSizeOption = SubtitleSizeOption.MEDIUM,
    val color: SubtitleColorOption = SubtitleColorOption.WHITE,
    val backgroundOpacity: SubtitleBgOpacityOption = SubtitleBgOpacityOption.MEDIUM,
)

@OptIn(UnstableApi::class)
object SubtitleStyleApplier {
    fun buildCaptionStyle(style: SubtitleStylePreferences): CaptionStyleCompat =
        CaptionStyleCompat(
            style.color.argbColor,
            style.backgroundOpacity.argbBackgroundColor,
            AndroidColor.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
            AndroidColor.BLACK,
            null,
        )

    fun applyToPlayerView(playerView: PlayerView, style: SubtitleStylePreferences) {
        val subtitleView = playerView.subtitleView ?: return
        subtitleView.setApplyEmbeddedStyles(false)
        subtitleView.setApplyEmbeddedFontSizes(false)
        subtitleView.setStyle(buildCaptionStyle(style))
        subtitleView.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, style.size.textSizeSp)
    }
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubtitleStyleControls(
    style: SubtitleStylePreferences,
    onSelectSize: (SubtitleSizeOption) -> Unit,
    onSelectColor: (SubtitleColorOption) -> Unit,
    onSelectBgOpacity: (SubtitleBgOpacityOption) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.player_subtitle_size_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SubtitleSizeOption.entries.forEach { sizeOption ->
                val selected = style.size == sizeOption
                FilterChip(
                    selected = selected,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectSize(sizeOption)
                    },
                    label = { Text(sizeOption.label) },
                    modifier = Modifier.testTag("subtitle_size_${sizeOption.name.lowercase()}"),
                )
            }
        }

        Text(
            text = stringResource(R.string.player_subtitle_color_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SubtitleColorOption.entries.forEach { colorOption ->
                val selected = style.color == colorOption
                Surface(
                    shape = CircleShape,
                    color = Color(colorOption.argbColor),
                    border = BorderStroke(
                        width = if (selected) 3.dp else 1.dp,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .semantics { contentDescription = "${colorOption.label} subtitles" }
                        .clickable(role = Role.Button) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectColor(colorOption)
                        }
                        .testTag("subtitle_color_${colorOption.name.lowercase()}"),
                ) {
                    if (selected) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Selected",
                                tint = Color(0xFF090B10),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }

        Text(
            text = stringResource(R.string.player_subtitle_bg_opacity_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SubtitleBgOpacityOption.entries.forEach { opacityOption ->
                val selected = style.backgroundOpacity == opacityOption
                FilterChip(
                    selected = selected,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectBgOpacity(opacityOption)
                    },
                    label = { Text(opacityOption.label) },
                    modifier = Modifier.testTag("subtitle_bg_${opacityOption.name.lowercase()}"),
                )
            }
        }

        // Live preview chip
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF1A2233))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(style.backgroundOpacity.argbBackgroundColor))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.player_subtitle_preview),
                    color = Color(style.color.argbColor),
                    fontSize = androidx.compose.ui.unit.TextUnit(
                        style.size.textSizeSp.coerceAtMost(22f),
                        androidx.compose.ui.unit.TextUnitType.Sp,
                    ),
                )
            }
        }
    }
}
