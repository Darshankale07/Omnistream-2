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
 * Redesigned eye-friendly OmniStream geometric emblem:
 * Circular / infinity stream motif in smooth indigo-violet gradient (#6C5CE7 -> #8B5CF6 -> #A78BFA)
 * framing a soft rounded play triangle over a dark midnight-navy (#0E0E1A) badge.
 */
@Composable
fun OmniStreamLogoMark(
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val center = Offset(w * 0.5f, h * 0.5f)
        val radius = w * 0.46f

        val streamGradient = Brush.linearGradient(
            colors = listOf(Color(0xFF6C5CE7), Color(0xFF8B5CF6), Color(0xFFA78BFA)),
            start = Offset(w * 0.1f, h * 0.15f),
            end = Offset(w * 0.9f, h * 0.85f),
        )
        val reverseStreamGradient = Brush.linearGradient(
            colors = listOf(Color(0xFFA78BFA), Color(0xFF8B5CF6), Color(0xFF6C5CE7)),
            start = Offset(w * 0.9f, h * 0.2f),
            end = Offset(w * 0.1f, h * 0.85f),
        )

        // Subtle dark midnight-navy circular badge
        drawCircle(
            color = Color(0xFF0E0E1A),
            radius = radius,
            center = center,
        )

        // Soft ambient purple-indigo radial glow inside badge
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFF6C5CE7).copy(alpha = 0.28f),
                    Color(0xFF8B5CF6).copy(alpha = 0.08f),
                    Color.Transparent,
                ),
                center = center,
                radius = radius,
            ),
            radius = radius,
            center = center,
        )

        val strokeW = (w * 0.085f).coerceAtLeast(1.8f)

        // Primary flowing circular / infinity stream upper-left arc
        val upperStream = Path().apply {
            moveTo(w * 0.20f, h * 0.56f)
            cubicTo(
                w * 0.16f, h * 0.24f,
                w * 0.54f, h * 0.10f,
                w * 0.78f, h * 0.30f,
            )
            cubicTo(
                w * 0.88f, h * 0.38f,
                w * 0.86f, h * 0.52f,
                w * 0.76f, h * 0.58f,
            )
        }
        drawPath(
            path = upperStream,
            brush = streamGradient,
            style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        // Complementary lower-right infinity stream loop
        val lowerStream = Path().apply {
            moveTo(w * 0.80f, h * 0.44f)
            cubicTo(
                w * 0.84f, h * 0.76f,
                w * 0.46f, h * 0.90f,
                w * 0.22f, h * 0.70f,
            )
            cubicTo(
                w * 0.12f, h * 0.62f,
                w * 0.14f, h * 0.48f,
                w * 0.24f, h * 0.42f,
            )
        }
        drawPath(
            path = lowerStream,
            brush = reverseStreamGradient,
            style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        // Soft rounded play triangle centered inside the stream emblem
        val playTriangle = Path().apply {
            moveTo(w * 0.43f, h * 0.36f)
            lineTo(w * 0.64f, h * 0.48f)
            quadraticTo(w * 0.68f, h * 0.50f, w * 0.64f, h * 0.52f)
            lineTo(w * 0.43f, h * 0.64f)
            quadraticTo(w * 0.39f, h * 0.66f, w * 0.39f, h * 0.61f)
            lineTo(w * 0.39f, h * 0.39f)
            quadraticTo(w * 0.39f, h * 0.34f, w * 0.43f, h * 0.36f)
            close()
        }
        drawPath(
            path = playTriangle,
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFFF8FAFC), Color(0xFFDDD6FE)),
                start = Offset(w * 0.38f, h * 0.34f),
                end = Offset(w * 0.66f, h * 0.66f),
            ),
        )
    }
}

/**
 * Clean modern sans-serif brand wordmark: "Omni" (Crisp White) + "Stream" (#6C5CE7 -> #8B5CF6 gradient).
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
                        listOf(Color(0xFF6C5CE7), Color(0xFF8B5CF6), Color(0xFFA78BFA)),
                    ),
                    fontWeight = FontWeight.SemiBold,
                ),
            ) {
                append("Stream")
            }
        }
    }
    Text(
        text = brandText,
        fontFamily = OutfitFontFamily,
        fontSize = fontSize,
        letterSpacing = (-0.25).sp,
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
    progressFraction: Float = 0f,
) {
    val shape = RoundedCornerShape(999.dp)
    val clampedProgress = progressFraction.coerceIn(0f, 1f)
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
            .pressScaleClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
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
        if (clampedProgress > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color.White.copy(alpha = 0.22f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(clampedProgress)
                        .height(3.dp)
                        .background(Color.White),
                )
            }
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
