package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.AmoledCardGlass
import com.example.ui.theme.BrandDiagonalBrush
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandGradientColors
import com.example.ui.theme.BrandLogoGradientColors
import com.example.ui.theme.BrandMagentaPurple
import com.example.ui.theme.BrandPrimaryBrush
import com.example.ui.theme.BrandPrismPurple
import com.example.ui.theme.BrandVividViolet
import com.example.ui.theme.GlassSpecularBorderBrush
import com.example.ui.theme.LocalAmoledBlackEnabled
import com.example.ui.theme.MidnightCardGlass
import com.example.ui.theme.MidnightHeaderGlass
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.OutfitFontFamily
import com.example.ui.theme.TextPrimary

/**
 * Subtle tactile 0.97f press scale + gentle haptic feedback for cards & pill buttons.
 */
fun Modifier.pressScaleClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
    role: Role = Role.Button,
    hapticEnabled: Boolean = true,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "press_scale",
    )
    this
        .scale(scale)
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            role = role,
            onClick = {
                if (hapticEnabled) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
        )
}

/**
 * Custom rounded play-triangle prism mark drawn in Compose Canvas with #3B82F6 -> #9333EA gradient.
 */
@Composable
fun OmniStreamLogoMark(
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val prismBrush = Brush.linearGradient(
            colors = BrandLogoGradientColors,
            start = Offset(0f, 0f),
            end = Offset(w, h),
        )

        // Subtle outer soft prism halo
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    BrandElectricBlue.copy(alpha = 0.28f),
                    BrandPrismPurple.copy(alpha = 0.08f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.5f, h * 0.5f),
                radius = w * 0.62f,
            ),
            radius = w * 0.62f,
            center = Offset(w * 0.5f, h * 0.5f),
        )

        // Rounded play-triangle prism path
        val path = Path().apply {
            moveTo(w * 0.24f, h * 0.14f)
            lineTo(w * 0.84f, h * 0.45f)
            quadraticTo(w * 0.92f, h * 0.50f, w * 0.84f, h * 0.55f)
            lineTo(w * 0.24f, h * 0.86f)
            quadraticTo(w * 0.15f, h * 0.90f, w * 0.15f, h * 0.79f)
            lineTo(w * 0.15f, h * 0.21f)
            quadraticTo(w * 0.15f, h * 0.10f, w * 0.24f, h * 0.14f)
            close()
        }

        drawPath(path = path, brush = prismBrush)

        // Specular prism facet highlight along top edge
        val facet = Path().apply {
            moveTo(w * 0.22f, h * 0.20f)
            lineTo(w * 0.75f, h * 0.48f)
            lineTo(w * 0.22f, h * 0.50f)
            close()
        }
        drawPath(
            path = facet,
            brush = Brush.linearGradient(
                colors = listOf(Color.White.copy(alpha = 0.34f), Color.Transparent),
                start = Offset(w * 0.15f, h * 0.15f),
                end = Offset(w * 0.75f, h * 0.52f),
            ),
        )

        // Subtle crisp outline
        drawPath(
            path = path,
            brush = Brush.linearGradient(
                colors = listOf(Color.White.copy(alpha = 0.42f), Color.Transparent),
                start = Offset(0f, 0f),
                end = Offset(w, h),
            ),
            style = Stroke(width = w * 0.045f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * Brand wordmark: "Omni" (White Bold) + "stream" (Electric Blue -> Violet Bold gradient).
 */
@Composable
fun OmniStreamWordmark(
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 20.sp,
) {
    val brandText = remember {
        buildAnnotatedString {
            withStyle(SpanStyle(color = TextPrimary, fontWeight = FontWeight.Bold)) {
                append("Omni")
            }
            withStyle(
                SpanStyle(
                    brush = Brush.horizontalGradient(
                        listOf(BrandElectricBlue, BrandVividViolet, BrandMagentaPurple),
                    ),
                    fontWeight = FontWeight.Bold,
                ),
            ) {
                append("stream")
            }
        }
    }
    Text(
        text = brandText,
        fontFamily = OutfitFontFamily,
        fontSize = fontSize,
        letterSpacing = (-0.3).sp,
        modifier = modifier,
    )
}

/**
 * Complete Prism Logo + Wordmark lockup.
 */
@Composable
fun OmniStreamBrandLockup(
    modifier: Modifier = Modifier,
    logoSize: Dp = 26.dp,
    fontSize: TextUnit = 19.sp,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OmniStreamLogoMark(size = logoSize)
        OmniStreamWordmark(fontSize = fontSize)
    }
}

/**
 * Midnight Glass frosted card surface (#121423 @ 85% alpha or AMOLED equivalent)
 * with a 1.dp specular gradient border (#24FFFFFF top-left -> #0AFFFFFF bottom-right).
 */
@Composable
fun MidnightGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(18.dp),
    containerColor: Color? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val isAmoled = LocalAmoledBlackEnabled.current
    val fill = containerColor ?: if (isAmoled) AmoledCardGlass else MidnightCardGlass
    Box(
        modifier = modifier
            .clip(shape)
            .background(fill)
            .border(width = 1.dp, brush = GlassSpecularBorderBrush, shape = shape),
        content = content,
    )
}

/**
 * Signature glowing gradient primary CTA pill (Electric Blue -> Vivid Violet -> Magenta Purple).
 */
@Composable
fun MidnightGradientPlayButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = Icons.Filled.PlayArrow,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .drawBehind {
                if (enabled) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                BrandVividViolet.copy(alpha = 0.34f),
                                BrandElectricBlue.copy(alpha = 0.14f),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = size.maxDimension * 0.72f,
                        ),
                        radius = size.maxDimension * 0.72f,
                        center = center,
                    )
                }
            }
            .clip(shape)
            .background(
                brush = if (enabled) BrandPrimaryBrush else Brush.horizontalGradient(
                    listOf(Color(0xFF2B2F45), Color(0xFF2B2F45)),
                ),
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.32f), Color.Transparent),
                ),
                shape = shape,
            )
            .pressScaleClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(19.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Secondary frosted glass pill CTA button (e.g., "Details", "Resume", "My List").
 */
@Composable
fun MidnightGlassPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(shape)
            .background(Color(0xB8191C30))
            .border(width = 1.dp, brush = GlassSpecularBorderBrush, shape = shape)
            .pressScaleClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = TextPrimary,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Circular glass action button: 40.dp visual glass disc inside a 48.dp minimum touch target.
 */
@Composable
fun MidnightCircularGlassButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String? = null,
    isAccentBadge: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val baseModifier = if (testTag != null) modifier.testTag(testTag) else modifier
    Box(
        modifier = baseModifier
            .size(48.dp)
            .semantics { this.contentDescription = contentDescription }
            .pressScaleClickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(
                    brush = if (isAccentBadge) {
                        BrandDiagonalBrush
                    } else {
                        Brush.linearGradient(
                            listOf(Color(0xCC191C30), Color(0xB3121423)),
                        )
                    },
                )
                .border(
                    width = 1.dp,
                    brush = if (isAccentBadge) {
                        Brush.linearGradient(
                            listOf(Color.White.copy(alpha = 0.45f), Color.White.copy(alpha = 0.10f)),
                        )
                    } else {
                        GlassSpecularBorderBrush
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

/**
 * Scroll-aware floating top header for Home and Category tabs.
 * Transparent gradient scrim at scroll 0, smoothly animating to frosted #D9090B14 on scroll down.
 */
@Composable
fun MidnightFloatingHeader(
    isScrolled: Boolean,
    onOpenSearch: () -> Unit,
    onOpenAiringAlerts: () -> Unit,
    onOpenProfileMore: () -> Unit,
    modifier: Modifier = Modifier,
    profileInitial: String = "D",
) {
    val isAmoled = LocalAmoledBlackEnabled.current
    val scrolledFill = if (isAmoled) Color(0xE6000000) else MidnightHeaderGlass
    val animatedBg by animateColorAsState(
        targetValue = if (isScrolled) scrolledFill else Color.Transparent,
        animationSpec = tween(durationMillis = 220),
        label = "floating_header_bg",
    )
    val hairlineAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "floating_header_hairline",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        if (isScrolled) animatedBg else Color(0xB807070F),
                        if (isScrolled) animatedBg else Color(0x5507070F),
                        if (isScrolled) animatedBg else Color.Transparent,
                    ),
                ),
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 16.dp, end = 10.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            OmniStreamBrandLockup(
                modifier = Modifier.testTag("top_bar_brand_logo"),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                MidnightCircularGlassButton(
                    contentDescription = "Search movies, series and anime",
                    onClick = onOpenSearch,
                    testTag = "top_bar_search_button",
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = TextPrimary,
                        modifier = Modifier.size(19.dp),
                    )
                }

                MidnightCircularGlassButton(
                    contentDescription = "Airing schedule and alerts",
                    onClick = onOpenAiringAlerts,
                    testTag = "top_bar_alerts_button",
                ) {
                    Icon(
                        imageVector = OmniIcons.Bell,
                        contentDescription = null,
                        tint = TextPrimary,
                        modifier = Modifier.size(19.dp),
                    )
                }

                MidnightCircularGlassButton(
                    contentDescription = "Open More hub and library",
                    onClick = onOpenProfileMore,
                    testTag = "top_bar_profile_button",
                    isAccentBadge = true,
                ) {
                    Text(
                        text = profileInitial,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
            }
        }

        if (hairlineAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .align(Alignment.BottomCenter)
                    .background(Color.White.copy(alpha = 0.12f * hairlineAlpha)),
            )
        }
    }
}

/**
 * Glowing electric-blue -> violet -> magenta progress bar used across Continue Watching & Downloads.
 */
@Composable
fun MidnightGradientProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
) {
    val clamped = progress.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0x33FFFFFF)),
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped)
                    .height(height)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Brush.horizontalGradient(BrandGradientColors)),
            )
        }
    }
}
