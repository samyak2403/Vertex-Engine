package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM
}

private val StudioDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = OnElectricCyan,
    primaryContainer = ElectricCyanContainer,
    onPrimaryContainer = OnElectricCyanContainer,
    secondary = LuminousSky,
    onSecondary = OnLuminousSky,
    secondaryContainer = LuminousSkyContainer,
    onSecondaryContainer = OnLuminousSkyContainer,
    tertiary = TelemetryVerified,
    onTertiary = OnElectricCyan,
    tertiaryContainer = TelemetryVerifiedContainer,
    onTertiaryContainer = StudioIce,
    background = ObsidianCanvas,
    onBackground = StudioIce,
    surface = SlateSurface,
    onSurface = StudioIce,
    surfaceVariant = SlateSurfaceContainer,
    onSurfaceVariant = StudioMuted,
    surfaceContainerLowest = ObsidianCanvas,
    surfaceContainerLow = SlateSurface,
    surfaceContainer = SlateSurfaceContainer,
    surfaceContainerHigh = SlateSurfaceHigh,
    surfaceContainerHighest = SlateSurfaceHigh,
    outline = SlateOutline,
    outlineVariant = SlateOutlineVariant,
    error = TelemetryError,
    onError = StudioIce,
    errorContainer = TelemetryErrorContainer,
    onErrorContainer = StudioIce
)

private val StudioLightColorScheme = lightColorScheme(
    primary = DeepCyanPrimary,
    onPrimary = OnDeepCyan,
    primaryContainer = DeepCyanContainer,
    onPrimaryContainer = OnDeepCyanContainer,
    secondary = DeepSkySecondary,
    onSecondary = OnDeepSky,
    secondaryContainer = DeepSkyContainer,
    onSecondaryContainer = OnDeepSkyContainer,
    tertiary = TelemetryVerified,
    onTertiary = CrispWhiteSurface,
    background = AlabasterCanvas,
    onBackground = InkPrimary,
    surface = CrispWhiteSurface,
    onSurface = InkPrimary,
    surfaceVariant = SoftSlateContainer,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = CrispWhiteSurface,
    surfaceContainerLow = AlabasterCanvas,
    surfaceContainer = SoftSlateContainer,
    surfaceContainerHigh = SoftSlateHigh,
    surfaceContainerHighest = SoftSlateHigh,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = TelemetryError,
    onError = CrispWhiteSurface,
    errorContainer = ColorTokens.LightErrorBg,
    onErrorContainer = InkPrimary
)

private object ColorTokens {
    val LightErrorBg = androidx.compose.ui.graphics.Color(0xFFFFE4E6)
}

val StudioShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun VertexEngineTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    MaterialTheme(
        colorScheme = if (useDark) StudioDarkColorScheme else StudioLightColorScheme,
        typography = Typography,
        shapes = StudioShapes,
        content = content
    )
}
