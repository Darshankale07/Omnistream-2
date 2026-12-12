package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val MidnightGlassColorScheme = darkColorScheme(
    primary = BrandElectricBlue,
    onPrimary = Color.White,
    primaryContainer = CinemaAccentContainer,
    onPrimaryContainer = OnCinemaAccentContainer,
    secondary = BrandVividViolet,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF231D46),
    onSecondaryContainer = Color(0xFFEDE9FE),
    tertiary = LiveCoral,
    onTertiary = OnLiveCoral,
    tertiaryContainer = LiveCoralContainer,
    onTertiaryContainer = OnLiveCoralContainer,
    background = MidnightCanvas,
    onBackground = TextPrimary,
    surface = MidnightSurface,
    onSurface = TextPrimary,
    surfaceVariant = MidnightCardSolid,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = MidnightCanvas,
    surfaceContainerLow = MidnightSurface,
    surfaceContainer = MidnightCardSolid,
    surfaceContainerHigh = MidnightSheet,
    surfaceContainerHighest = Color(0xFF222640),
    outline = CinemaHairlineStrong,
    outlineVariant = CinemaHairline,
    error = LiveCoral,
    onError = OnLiveCoral,
    errorContainer = LiveCoralContainer,
    onErrorContainer = OnLiveCoralContainer,
)

private val PureAmoledColorScheme = darkColorScheme(
    primary = BrandElectricBlue,
    onPrimary = Color.White,
    primaryContainer = CinemaAccentContainer,
    onPrimaryContainer = OnCinemaAccentContainer,
    secondary = BrandVividViolet,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF1D183B),
    onSecondaryContainer = Color(0xFFEDE9FE),
    tertiary = LiveCoral,
    onTertiary = OnLiveCoral,
    tertiaryContainer = LiveCoralContainer,
    onTertiaryContainer = OnLiveCoralContainer,
    background = AmoledCanvas,
    onBackground = TextPrimary,
    surface = AmoledCanvas,
    onSurface = TextPrimary,
    surfaceVariant = AmoledCard,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = AmoledCanvas,
    surfaceContainerLow = AmoledSurface,
    surfaceContainer = AmoledCard,
    surfaceContainerHigh = AmoledSheet,
    surfaceContainerHighest = Color(0xFF1B1F33),
    outline = CinemaHairlineStrong,
    outlineVariant = CinemaHairline,
    error = LiveCoral,
    onError = OnLiveCoral,
    errorContainer = LiveCoralContainer,
    onErrorContainer = OnLiveCoralContainer,
)

private val OmniShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

val LocalAmoledBlackEnabled = staticCompositionLocalOf { false }

@Composable
fun OmniStreamTheme(
    amoledPureBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val scheme = if (amoledPureBlack) PureAmoledColorScheme else MidnightGlassColorScheme
    CompositionLocalProvider(LocalAmoledBlackEnabled provides amoledPureBlack) {
        MaterialTheme(
            colorScheme = scheme,
            typography = OmniTypography,
            shapes = OmniShapes,
            content = content,
        )
    }
}
