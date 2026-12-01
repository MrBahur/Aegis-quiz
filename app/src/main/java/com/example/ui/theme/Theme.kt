package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

private val AegisDarkColorScheme = darkColorScheme(
    primary = AegisGold,
    onPrimary = ObsidianOnGold,
    primaryContainer = AegisGoldContainer,
    onPrimaryContainer = AegisGoldBright,
    secondary = RadiantTeal,
    onSecondary = ObsidianBg,
    secondaryContainer = RadiantTealContainer,
    onSecondaryContainer = RadiantTeal,
    tertiary = DireEmber,
    onTertiary = IvoryPrimary,
    tertiaryContainer = DireEmberContainer,
    onTertiaryContainer = ColorTokens.EmberText,
    background = ObsidianBg,
    onBackground = IvoryPrimary,
    surface = ForgedSlate,
    onSurface = IvoryPrimary,
    surfaceVariant = IronCharcoal,
    onSurfaceVariant = MistSecondary,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = ForgedSlate,
    surfaceContainer = IronCharcoal,
    surfaceContainerHigh = SteelSurfaceHigh,
    surfaceContainerHighest = SteelOutline,
    outline = SteelOutline,
    outlineVariant = SteelOutlineSubtle,
    error = DireEmber,
    onError = IvoryPrimary,
    errorContainer = DireEmberContainer,
    onErrorContainer = IvoryPrimary
)

private object ColorTokens {
    val EmberText = androidx.compose.ui.graphics.Color(0xFFFCA5A5)
}

val AegisShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun AegisQuizTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = AegisDarkColorScheme,
        typography = AegisTypography,
        shapes = AegisShapes,
        content = content
    )
}
