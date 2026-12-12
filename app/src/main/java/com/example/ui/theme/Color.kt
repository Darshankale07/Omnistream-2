package com.example.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// ============================================================================
// Midnight Glass OTT Design System (Default) & Pure AMOLED Black
// ============================================================================

// Deep Midnight Canvas & Surfaces
val MidnightCanvas = Color(0xFF07070F)
val MidnightSurface = Color(0xFF0C0E1A)
val MidnightCardSolid = Color(0xFF121423)
val MidnightCardGlass = Color(0xD9121423) // #121423 at 85% alpha
val MidnightSheet = Color(0xFF191C30)
val MidnightNavGlass = Color(0xE60B0D18) // Translucent dark glass nav bar
val MidnightHeaderGlass = Color(0xD9090B14) // Frosted floating header on scroll

// Pure AMOLED Black Palette
val AmoledCanvas = Color(0xFF000000)
val AmoledSurface = Color(0xFF06070B)
val AmoledCard = Color(0xFF0D0F18)
val AmoledCardGlass = Color(0xD90B0D14)
val AmoledSheet = Color(0xFF141726)
val AmoledNavGlass = Color(0xEB05060B)

// Specular Glass Borders & Dividers
val GlassBorderTopLeft = Color(0x24FFFFFF) // #24FFFFFF specular top-left highlight
val GlassBorderBottomRight = Color(0x0AFFFFFF) // #0AFFFFFF subtle bottom-right edge
val GlassNavHairline = Color(0x1FFFFFFF) // 0.5.dp top hairline on bottom bar
val CinemaHairline = Color(0x18FFFFFF)
val HairlineDivider = CinemaHairline
val CinemaHairlineStrong = Color(0x2EFFFFFF)

// Signature Brand Gradient: Electric Blue -> Vivid Violet -> Magenta Purple
val BrandElectricBlue = Color(0xFF3B82F6)
val BrandVividViolet = Color(0xFF8B5CF6)
val BrandPrismPurple = Color(0xFF9333EA)
val BrandMagentaPurple = Color(0xFFC026D3)

val BrandGradientColors = listOf(
    BrandElectricBlue,
    BrandVividViolet,
    BrandMagentaPurple,
)

val BrandLogoGradientColors = listOf(
    BrandElectricBlue,
    BrandPrismPurple,
)

val BrandPrimaryBrush = Brush.horizontalGradient(BrandGradientColors)
val BrandDiagonalBrush = Brush.linearGradient(BrandGradientColors)
val GlassSpecularBorderBrush = Brush.linearGradient(
    colors = listOf(GlassBorderTopLeft, GlassBorderBottomRight),
)

// High-Contrast Text Hierarchy
val TextPrimary = Color(0xFFF8FAFC)
val TextSecondary = Color(0xFFA1A8C0)
val TextMuted = Color(0xFF6E7691)

// Functional Accents
val CinemaAccentBlue = BrandElectricBlue
val CinemaAccentIndigo = BrandVividViolet
val CinemaAccentContainer = Color(0xFF1A2040)
val OnCinemaAccentContainer = Color(0xFFE0E7FF)

// Live badge coral & destructive actions
val LiveCoral = Color(0xFFEF4444)
val OnLiveCoral = Color(0xFFFFFFFF)
val LiveCoralContainer = Color(0xFF3B1217)
val OnLiveCoralContainer = Color(0xFFFEE2E2)

// Soft gold strictly for star rating icons & flame rank badges
val RatingGold = Color(0xFFF5C518)
val RankFlameOrange = Color(0xFFFF7A45)

// Shimmer tokens tuned to Midnight Glass
val ShimmerBase = Color(0xFF121423)
val ShimmerHighlight = Color(0xFF20253D)

// ============================================================================
// Compatibility aliases retained so existing composables & tests stay seamless
// ============================================================================
val PantherCanvas = MidnightCanvas
val PantherSurface = MidnightSurface
val PantherCard = MidnightCardSolid
val PantherSheet = MidnightSheet

val CinemaWhiteCta = Color(0xFFFFFFFF)
val OnCinemaWhiteCta = MidnightCanvas
val CinemaCtaBg = CinemaWhiteCta
val CinemaCtaText = OnCinemaWhiteCta

val ObsidianVoid = MidnightCanvas
val MidnightSlate = MidnightSurface
val CinemaCard = MidnightCardSolid
val CinemaCardHigh = MidnightSheet
val CinemaOutline = CinemaHairlineStrong
val CinemaOutlineVariant = CinemaHairline
val CinemaGold = CinemaWhiteCta
val OnCinemaGold = OnCinemaWhiteCta
val CinemaGoldContainer = CinemaAccentContainer
val OnCinemaGoldContainer = OnCinemaAccentContainer
val SignalTeal = BrandElectricBlue
val OnSignalTeal = Color(0xFFFFFFFF)
val SignalTealContainer = Color(0xFF182242)
val OnSignalTealContainer = Color(0xFFDBEAFE)
