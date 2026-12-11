package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp

private val PantherGreyColorScheme = darkColorScheme(
    primary = CinemaWhiteCta,
    onPrimary = OnCinemaWhiteCta,
    primaryContainer = CinemaAccentContainer,
    onPrimaryContainer = OnCinemaAccentContainer,
    secondary = CinemaAccentBlue,
    onSecondary = OnSignalTeal,
    secondaryContainer = ColorTokens.IndigoContainer,
    onSecondaryContainer = OnCinemaAccentContainer,
    tertiary = LiveCoral,
    onTertiary = OnLiveCoral,
    tertiaryContainer = LiveCoralContainer,
    onTertiaryContainer = OnLiveCoralContainer,
    background = PantherCanvas,
    onBackground = TextPrimary,
    surface = PantherSurface,
    onSurface = TextPrimary,
    surfaceVariant = PantherCard,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = PantherCanvas,
    surfaceContainerLow = PantherSurface,
    surfaceContainer = PantherCard,
    surfaceContainerHigh = PantherSheet,
    surfaceContainerHighest = PantherSheet,
    outline = CinemaHairlineStrong,
    outlineVariant = CinemaHairline,
    error = LiveCoral,
    onError = OnLiveCoral,
    errorContainer = LiveCoralContainer,
    onErrorContainer = OnLiveCoralContainer,
)

private val PureAmoledColorScheme = darkColorScheme(
    primary = CinemaWhiteCta,
    onPrimary = OnCinemaWhiteCta,
    primaryContainer = CinemaAccentContainer,
    onPrimaryContainer = OnCinemaAccentContainer,
    secondary = CinemaAccentBlue,
    onSecondary = OnSignalTeal,
    secondaryContainer = ColorTokens.IndigoContainer,
    onSecondaryContainer = OnCinemaAccentContainer,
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
    surfaceContainerHighest = AmoledSheet,
    outline = CinemaHairlineStrong,
    outlineVariant = CinemaHairline,
    error = LiveCoral,
    onError = OnLiveCoral,
    errorContainer = LiveCoralContainer,
    onErrorContainer = OnLiveCoralContainer,
)

private object ColorTokens {
    val IndigoContainer = androidx.compose.ui.graphics.Color(0xFF1F2347)
}

private val OmniShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

val LocalAmoledBlackEnabled = staticCompositionLocalOf { false }

@Composable
fun OmniStreamTheme(
    amoledPureBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val scheme = if (amoledPureBlack) PureAmoledColorScheme else PantherGreyColorScheme
    CompositionLocalProvider(LocalAmoledBlackEnabled provides amoledPureBlack) {
        MaterialTheme(
            colorScheme = scheme,
            typography = OmniTypography,
            shapes = OmniShapes,
            content = content,
        )
    }
}
