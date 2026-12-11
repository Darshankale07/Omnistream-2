package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Mainstream Cinema Design System — Panther Grey (default) & Pure AMOLED Black
val PantherCanvas = Color(0xFF0F1014)
val AmoledCanvas = Color(0xFF000000)
val PantherSurface = Color(0xFF14161C)
val PantherCard = Color(0xFF181A20)
val PantherSheet = Color(0xFF22252E)
val AmoledSurface = Color(0xFF0B0C10)
val AmoledCard = Color(0xFF12141A)
val AmoledSheet = Color(0xFF1A1D24)

val CinemaHairline = Color(0x14FFFFFF) // #14FFFFFF hairline divider
val HairlineDivider = CinemaHairline
val CinemaHairlineStrong = Color(0x28FFFFFF)

// Solid white primary CTA with dark Panther text
val CinemaWhiteCta = Color(0xFFFFFFFF)
val OnCinemaWhiteCta = Color(0xFF0F1014)
val CinemaCtaBg = CinemaWhiteCta
val CinemaCtaText = OnCinemaWhiteCta

// Subtle electric blue / indigo progress & secondary accent
val CinemaAccentBlue = Color(0xFF3B82F6)
val CinemaAccentIndigo = Color(0xFF6366F1)
val CinemaAccentContainer = Color(0xFF1E2942)
val OnCinemaAccentContainer = Color(0xFFDBEAFE)

// Live badge coral (reserved strictly for live broadcasts & destructive actions)
val LiveCoral = Color(0xFFEF4444)
val OnLiveCoral = Color(0xFFFFFFFF)
val LiveCoralContainer = Color(0xFF3B1217)
val OnLiveCoralContainer = Color(0xFFFEE2E2)

// Soft gold strictly for star rating icons
val RatingGold = Color(0xFFF5C518)

// Text hierarchy
val TextPrimary = Color(0xFFF8FAFC)
val TextSecondary = Color(0xFF9CA3AF)
val TextMuted = Color(0xFF6B7280)

// Shimmer tokens matching Panther Grey
val ShimmerBase = Color(0xFF181A20)
val ShimmerHighlight = Color(0xFF262A34)

// Legacy aliases retained so existing composables stay binary-compatible
val ObsidianVoid = PantherCanvas
val MidnightSlate = PantherSurface
val CinemaCard = PantherCard
val CinemaCardHigh = PantherSheet
val CinemaOutline = CinemaHairlineStrong
val CinemaOutlineVariant = CinemaHairline
val CinemaGold = CinemaWhiteCta
val OnCinemaGold = OnCinemaWhiteCta
val CinemaGoldContainer = CinemaAccentContainer
val OnCinemaGoldContainer = OnCinemaAccentContainer
val SignalTeal = CinemaAccentBlue
val OnSignalTeal = Color(0xFFFFFFFF)
val SignalTealContainer = Color(0xFF1A243B)
val OnSignalTealContainer = Color(0xFFDBEAFE)
