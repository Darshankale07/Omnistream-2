package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.entity.ContentReactionType
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandPrimaryBrush
import com.example.ui.theme.GlassSpecularBorderBrush
import com.example.ui.theme.MidnightCardGlass
import com.example.ui.theme.MidnightSheet
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

/**
 * Compact frosted Midnight Glass 3-pill reaction bar (`Love`, `Like`, `Not for me`).
 * Tapping an already-selected pill toggles it off cleanly with gentle press scale + subtle haptic feedback.
 */
@Composable
fun ContentReactionBar(
    selectedReaction: ContentReactionType?,
    onSelectReaction: (ContentReactionType) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("content_reaction_bar"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ReactionGlassPill(
            label = stringResource(R.string.reaction_love),
            icon = if (selectedReaction == ContentReactionType.LOVE) {
                Icons.Filled.Favorite
            } else {
                Icons.Filled.FavoriteBorder
            },
            selected = selectedReaction == ContentReactionType.LOVE,
            highlightAccent = true,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSelectReaction(ContentReactionType.LOVE)
            },
            modifier = Modifier
                .weight(1f)
                .testTag("reaction_pill_love"),
        )
        ReactionGlassPill(
            label = stringResource(R.string.reaction_like),
            icon = Icons.Filled.ThumbUp,
            selected = selectedReaction == ContentReactionType.LIKE,
            highlightAccent = false,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSelectReaction(ContentReactionType.LIKE)
            },
            modifier = Modifier
                .weight(1f)
                .testTag("reaction_pill_like"),
        )
        ReactionGlassPill(
            label = stringResource(R.string.reaction_not_for_me),
            icon = Icons.Filled.Close,
            selected = selectedReaction == ContentReactionType.NOT_FOR_ME,
            highlightAccent = false,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSelectReaction(ContentReactionType.NOT_FOR_ME)
            },
            modifier = Modifier
                .weight(1.15f)
                .testTag("reaction_pill_not_for_me"),
        )
    }
}

@Composable
private fun ReactionGlassPill(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    highlightAccent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(999.dp)
    val bgModifier = when {
        selected && highlightAccent -> Modifier.background(BrandPrimaryBrush, shape)
        selected -> Modifier.background(MidnightSheet, shape)
        else -> Modifier.background(MidnightCardGlass, shape)
    }
    val borderModifier = when {
        selected && highlightAccent -> Modifier.border(1.dp, Color.White.copy(alpha = 0.28f), shape)
        selected -> Modifier.border(1.dp, BrandElectricBlue.copy(alpha = 0.72f), shape)
        else -> Modifier.border(1.dp, GlassSpecularBorderBrush, shape)
    }
    val contentTint = when {
        selected && highlightAccent -> Color.White
        selected -> TextPrimary
        else -> TextSecondary
    }

    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .then(bgModifier)
            .then(borderModifier)
            .pressScaleClickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentTint,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                color = contentTint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Unobtrusive dismissible post-watch reaction prompt shown when playback reaches >= 85% completion.
 */
@Composable
fun PostWatchReactionPrompt(
    title: String,
    selectedReaction: ContentReactionType?,
    onSelectReaction: (ContentReactionType) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xE6121423),
        border = BorderStroke(1.dp, GlassSpecularBorderBrush),
        modifier = modifier
            .fillMaxWidth()
            .testTag("post_watch_reaction_prompt"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.reaction_post_watch_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                    )
                    if (title.isNotBlank()) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("post_watch_reaction_dismiss"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.reaction_post_watch_dismiss_cd),
                        tint = TextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            ContentReactionBar(
                selectedReaction = selectedReaction,
                onSelectReaction = onSelectReaction,
            )
        }
    }
}
