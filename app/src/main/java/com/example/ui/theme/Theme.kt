package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class RecovoExtendedColors(
    val intactGreen: Color,
    val intactContainer: Color,
    val ultraCyan: Color,
    val ultraCyanContainer: Color,
    val repairAmber: Color,
    val repairAmberContainer: Color,
    val fragmentedCoral: Color,
    val fragmentedCoralContainer: Color,
    val subtleBorder: Color,
    val hexBackground: Color
)

val LocalRecovoColors = staticCompositionLocalOf {
    RecovoExtendedColors(
        intactGreen = RecoveryEmerald,
        intactContainer = RecoveryEmeraldContainer,
        ultraCyan = UltraCyan,
        ultraCyanContainer = UltraCyanContainer,
        repairAmber = NeuralAmber,
        repairAmberContainer = NeuralAmberContainer,
        fragmentedCoral = FragmentedCoral,
        fragmentedCoralContainer = FragmentedCoralContainer,
        subtleBorder = ObsidianOutlineSubtle,
        hexBackground = ObsidianVoid
    )
}

private val RecovoDarkColorScheme = darkColorScheme(
    primary = RecoveryEmerald,
    onPrimary = Color(0xFF002419),
    primaryContainer = RecoveryEmeraldContainer,
    onPrimaryContainer = RecoveryEmeraldOnContainer,
    secondary = UltraCyan,
    onSecondary = Color(0xFF002530),
    secondaryContainer = UltraCyanContainer,
    onSecondaryContainer = UltraCyanOnContainer,
    tertiary = NeuralAmber,
    onTertiary = Color(0xFF2E1C00),
    tertiaryContainer = NeuralAmberContainer,
    onTertiaryContainer = NeuralAmberOnContainer,
    error = FragmentedCoral,
    onError = Color(0xFF3A000B),
    errorContainer = FragmentedCoralContainer,
    onErrorContainer = FragmentedCoralOnContainer,
    background = ObsidianVoid,
    onBackground = SlateTextPrimary,
    surface = ObsidianSurface,
    onSurface = SlateTextPrimary,
    surfaceVariant = ObsidianSurfaceContainer,
    onSurfaceVariant = SlateTextSecondary,
    surfaceContainerLowest = ObsidianVoid,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceContainer,
    surfaceContainerHigh = ObsidianSurfaceHigh,
    surfaceContainerHighest = Color(0xFF21313D),
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineSubtle
)

private val RecovoLightColorScheme = lightColorScheme(
    primary = LightEmeraldPrimary,
    onPrimary = Color.White,
    primaryContainer = LightEmeraldContainer,
    onPrimaryContainer = LightEmeraldOnContainer,
    secondary = LightCyanSecondary,
    onSecondary = Color.White,
    secondaryContainer = LightCyanContainer,
    onSecondaryContainer = LightCyanOnContainer,
    tertiary = LightAmberTertiary,
    onTertiary = Color.White,
    tertiaryContainer = LightAmberContainer,
    onTertiaryContainer = LightAmberOnContainer,
    error = LightCoralError,
    onError = Color.White,
    errorContainer = LightCoralContainer,
    onErrorContainer = LightCoralOnContainer,
    background = LightBg,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceContainer,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = LightBg,
    surfaceContainer = LightSurfaceContainer,
    surfaceContainerHigh = LightSurfaceHigh,
    surfaceContainerHighest = Color(0xFFCFDCE4),
    outline = LightOutline,
    outlineVariant = Color(0xFFD5E1E8)
)

private val RecovoDarkExtended = RecovoExtendedColors(
    intactGreen = RecoveryEmerald,
    intactContainer = RecoveryEmeraldContainer,
    ultraCyan = UltraCyan,
    ultraCyanContainer = UltraCyanContainer,
    repairAmber = NeuralAmber,
    repairAmberContainer = NeuralAmberContainer,
    fragmentedCoral = FragmentedCoral,
    fragmentedCoralContainer = FragmentedCoralContainer,
    subtleBorder = ObsidianOutlineSubtle,
    hexBackground = ObsidianVoid
)

private val RecovoLightExtended = RecovoExtendedColors(
    intactGreen = LightEmeraldPrimary,
    intactContainer = LightEmeraldContainer,
    ultraCyan = LightCyanSecondary,
    ultraCyanContainer = LightCyanContainer,
    repairAmber = LightAmberTertiary,
    repairAmberContainer = LightAmberContainer,
    fragmentedCoral = LightCoralError,
    fragmentedCoralContainer = LightCoralContainer,
    subtleBorder = Color(0xFFD2DFE7),
    hexBackground = Color(0xFF0E171D)
)

val RecovoShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun RecovoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) RecovoDarkColorScheme else RecovoLightColorScheme
    val extendedColors = if (darkTheme) RecovoDarkExtended else RecovoLightExtended

    CompositionLocalProvider(LocalRecovoColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = RecovoTypography,
            shapes = RecovoShapes,
            content = content
        )
    }
}

object RecovoThemeExtras {
    val colors: RecovoExtendedColors
        @Composable get() = LocalRecovoColors.current
}
