package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape

private val GoldAiDarkColorScheme = darkColorScheme(
    primary = InstitutionalGold,
    onPrimary = ObsidianBg,
    primaryContainer = InstitutionalGoldDim,
    onPrimaryContainer = InstitutionalGold,
    secondary = BullishGreen,
    onSecondary = ObsidianBg,
    secondaryContainer = BullishGreenDim,
    onSecondaryContainer = BullishGreen,
    tertiary = CyanAccent,
    onTertiary = ObsidianBg,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = CharcoalSurface,
    onSurface = TextPrimary,
    surfaceVariant = ElevatedSurface,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLow = CharcoalSurface,
    surfaceContainer = ElevatedSurface,
    surfaceContainerHigh = HighSurface,
    outline = BorderHairline,
    outlineVariant = BorderStrong,
    error = BearishRed,
    onError = TextPrimary,
    errorContainer = BearishRedDim,
    onErrorContainer = BearishRed
)

val TerminalShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(18.dp)
)

@Composable
fun GoldAiProTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = GoldAiDarkColorScheme,
        typography = TerminalTypography,
        shapes = TerminalShapes,
        content = content
    )
}
