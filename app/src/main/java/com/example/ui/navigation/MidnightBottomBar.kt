package com.example.ui.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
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
import com.example.ui.theme.AmoledNavGlass
import com.example.ui.theme.BrandDiagonalBrush
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandVividViolet
import com.example.ui.theme.GlassNavHairline
import com.example.ui.theme.GlassSpecularBorderBrush
import com.example.ui.theme.LocalAmoledBlackEnabled
import com.example.ui.theme.MidnightNavGlass
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary

data class MidnightNavTabItem(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector,
    val testTag: String,
)

/**
 * Translucent dark glass 5-tab Bottom Navigation Bar (#E60B0D18, 0.5.dp top hairline #1FFFFFFF)
 * with soft radial blue-violet glow + circular gradient icon badge on the active tab.
 * Uses flexible minimum heights so labels never clip at 1.3x system font scale on 360.dp widths.
 */
@Composable
fun MidnightGlassBottomBar(
    tabs: List<MidnightNavTabItem>,
    currentRoute: String?,
    onSelectTab: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isAmoled = LocalAmoledBlackEnabled.current
    val navBg = if (isAmoled) AmoledNavGlass else MidnightNavGlass
    val haptics = LocalHapticFeedback.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(navBg)
            .navigationBarsPadding()
            .testTag("midnight_bottom_bar"),
    ) {
        HorizontalDivider(thickness = 0.5.dp, color = GlassNavHairline)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 66.dp)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            tabs.forEach { tab ->
                val isSelected = currentRoute == tab.route
                val badgeScale by animateFloatAsState(
                    targetValue = if (isSelected) 1.04f else 0.96f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "nav_scale_${tab.route}",
                )
                val glowAlpha by animateFloatAsState(
                    targetValue = if (isSelected) 1f else 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "nav_glow_${tab.route}",
                )
                val labelColor by animateColorAsState(
                    targetValue = if (isSelected) TextPrimary else TextMuted,
                    label = "nav_label_${tab.route}",
                )
                val interactionSource = remember { MutableInteractionSource() }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 56.dp)
                        .semantics { selected = isSelected }
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab,
                            onClick = {
                                if (!isSelected) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                onSelectTab(tab.route)
                            },
                        )
                        .padding(horizontal = 2.dp, vertical = 2.dp)
                        .testTag(tab.testTag),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    MidnightNavIconBadge(
                        icon = tab.icon,
                        contentDescription = stringResource(tab.labelRes),
                        isSelected = isSelected,
                        badgeScale = badgeScale,
                        glowAlpha = glowAlpha,
                    )

                    Spacer(modifier = Modifier.height(3.dp))

                    Text(
                        text = stringResource(tab.labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = labelColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Adaptive Midnight Glass side NavigationRail used on expanded viewports (>= 600.dp width,
 * tablets, foldables, and landscape) for ergonomic thumb reach and wide-screen canonical layout.
 */
@Composable
fun MidnightGlassNavigationRail(
    tabs: List<MidnightNavTabItem>,
    currentRoute: String?,
    onSelectTab: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isAmoled = LocalAmoledBlackEnabled.current
    val navBg = if (isAmoled) AmoledNavGlass else MidnightNavGlass
    val haptics = LocalHapticFeedback.current

    Row(
        modifier = modifier
            .fillMaxHeight()
            .background(navBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("midnight_navigation_rail"),
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 84.dp, max = 96.dp)
                .fillMaxHeight()
                .padding(horizontal = 6.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        ) {
            tabs.forEach { tab ->
                val isSelected = currentRoute == tab.route
                val badgeScale by animateFloatAsState(
                    targetValue = if (isSelected) 1.04f else 0.96f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "rail_scale_${tab.route}",
                )
                val glowAlpha by animateFloatAsState(
                    targetValue = if (isSelected) 1f else 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "rail_glow_${tab.route}",
                )
                val labelColor by animateColorAsState(
                    targetValue = if (isSelected) TextPrimary else TextMuted,
                    label = "rail_label_${tab.route}",
                )
                val interactionSource = remember { MutableInteractionSource() }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .semantics { selected = isSelected }
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab,
                            onClick = {
                                if (!isSelected) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                onSelectTab(tab.route)
                            },
                        )
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                        .testTag(tab.testTag),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    MidnightNavIconBadge(
                        icon = tab.icon,
                        contentDescription = stringResource(tab.labelRes),
                        isSelected = isSelected,
                        badgeScale = badgeScale,
                        glowAlpha = glowAlpha,
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = stringResource(tab.labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = labelColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        VerticalDivider(thickness = 0.5.dp, color = GlassNavHairline)
    }
}

@Composable
private fun MidnightNavIconBadge(
    icon: ImageVector,
    contentDescription: String,
    isSelected: Boolean,
    badgeScale: Float,
    glowAlpha: Float,
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .scale(badgeScale)
            .drawBehind {
                if (glowAlpha > 0.01f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                BrandVividViolet.copy(alpha = 0.42f * glowAlpha),
                                BrandElectricBlue.copy(alpha = 0.20f * glowAlpha),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = size.maxDimension * 0.92f,
                        ),
                        radius = size.maxDimension * 0.92f,
                        center = center,
                    )
                }
            }
            .then(
                if (isSelected) {
                    Modifier
                        .clip(CircleShape)
                        .background(BrandDiagonalBrush)
                        .border(
                            width = 0.75.dp,
                            color = Color.White.copy(alpha = 0.35f),
                            shape = CircleShape,
                        )
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (isSelected) Color.White else TextMuted,
            modifier = Modifier.size(if (isSelected) 19.dp else 21.dp),
        )
    }
}

/**
 * Compact, non-blocking offline banner pinned gently near the top so users can jump straight
 * to their offline Downloads in one tap while Room-cached Home/Library lists remain browsable.
 */
@Composable
fun OfflineModeBanner(
    onViewDownloads: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isAmoled = LocalAmoledBlackEnabled.current
    val bgColor = if (isAmoled) Color(0xEB0A0C12) else Color(0xEB141729)
    val shape = RoundedCornerShape(16.dp)

    Surface(
        color = bgColor,
        shape = shape,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .border(width = 1.dp, brush = GlassSpecularBorderBrush, shape = shape)
            .testTag("offline_mode_banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = OmniIcons.InfoCircle,
                contentDescription = stringResource(R.string.offline_banner_message),
                tint = BrandElectricBlue,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(R.string.offline_banner_message),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                modifier = Modifier
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(BrandDiagonalBrush)
                    .clickable(role = Role.Button, onClick = onViewDownloads)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("offline_view_downloads_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = OmniIcons.DownloadDone,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.offline_banner_view_downloads),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
