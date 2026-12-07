package com.makibaby.sleep.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

@Immutable
data class MakiExtendedColors(
    val isDark: Boolean,
    val backgroundTop: Color,
    val backgroundBottom: Color,
    val heroTop: Color,
    val heroMid: Color,
    val heroBottom: Color,
    val cardSurface: Color,
    val cardSurfaceSoft: Color,
    val cardBorder: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    val accentSoft: Color,
    val buttonPrimaryBg: Color,
    val buttonPrimaryFg: Color,
    val statusSuccess: Color,
    val statusWarn: Color,
    val statusError: Color,
    val topBarContainer: Color
) {
    val screenBackgroundBrush: Brush
        get() = Brush.verticalGradient(listOf(backgroundTop, backgroundBottom))

    val heroBackgroundBrush: Brush
        get() = Brush.verticalGradient(listOf(heroTop, heroMid, heroBottom))
}

private val LightMakiColors = MakiExtendedColors(
    isDark = false,
    backgroundTop = PastelSkyBottom,
    backgroundBottom = DayCanvasBottom,
    heroTop = PastelSkyTop,
    heroMid = PastelSkyMid,
    heroBottom = PastelSkyBottom,
    cardSurface = Color(0xFAFFFFFF),
    cardSurfaceSoft = Color(0xFFF7FAFF),
    cardBorder = DayCardBorder,
    textPrimary = DeepNavyText,
    textSecondary = MutedSlate,
    accent = SkyIndigo,
    accentSoft = Color(0xFFDCEBFF),
    buttonPrimaryBg = DeepNavyText,
    buttonPrimaryFg = PureWhite,
    statusSuccess = CalmEmerald,
    statusWarn = WarmAmber,
    statusError = SoftRoseAlert,
    topBarContainer = Color(0xFFE5F0FF)
)

private val DarkMakiColors = MakiExtendedColors(
    isDark = true,
    backgroundTop = DeepMidnight,
    backgroundBottom = Color(0xFF0A142B),
    heroTop = Color(0xFF050A17),
    heroMid = Color(0xFF0B1836),
    heroBottom = Color(0xFF0A142B),
    cardSurface = SoftMidnight,
    cardSurfaceSoft = ElevatedMidnight,
    cardBorder = MidnightBorder,
    textPrimary = LightBodyText,
    textSecondary = DarkMutedText,
    accent = SoftPastelBlue,
    accentSoft = Color(0xFF1D335E),
    buttonPrimaryBg = SoftPastelBlue,
    buttonPrimaryFg = DeepMidnight,
    statusSuccess = CalmEmeraldDark,
    statusWarn = WarmAmberDark,
    statusError = SoftRoseAlertDark,
    topBarContainer = DeepMidnight
)

val LocalMakiColors = staticCompositionLocalOf { LightMakiColors }

private val MakiLightColorScheme = lightColorScheme(
    primary = DeepNavyText,
    onPrimary = PureWhite,
    primaryContainer = Color(0xFFD7E8FF),
    onPrimaryContainer = DeepNavyText,
    secondary = SkyIndigo,
    onSecondary = PureWhite,
    secondaryContainer = WarmCloudHighlight,
    onSecondaryContainer = DeepNavyText,
    background = PastelSkyBottom,
    onBackground = DeepNavyText,
    surface = PureWhite,
    onSurface = DeepNavyText,
    surfaceVariant = Color(0xFFEAF2FE),
    onSurfaceVariant = MutedSlate,
    outline = DayCardBorder,
    error = SoftRoseAlert,
    onError = PureWhite
)

private val MakiDarkColorScheme = darkColorScheme(
    primary = SoftPastelBlue,
    onPrimary = DeepMidnight,
    primaryContainer = ElevatedMidnight,
    onPrimaryContainer = LightBodyText,
    secondary = Color(0xFF7CA7F5),
    onSecondary = DeepMidnight,
    secondaryContainer = SoftMidnight,
    onSecondaryContainer = LightBodyText,
    background = DeepMidnight,
    onBackground = LightBodyText,
    surface = SoftMidnight,
    onSurface = LightBodyText,
    surfaceVariant = ElevatedMidnight,
    onSurfaceVariant = DarkMutedText,
    outline = MidnightBorder,
    error = SoftRoseAlertDark,
    onError = DeepMidnight
)

object MakiTheme {
    val colors: MakiExtendedColors
        @Composable get() = LocalMakiColors.current
}

@Composable
fun MakiBabySleepTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val extended = if (darkTheme) DarkMakiColors else LightMakiColors
    val colorScheme = if (darkTheme) MakiDarkColorScheme else MakiLightColorScheme

    CompositionLocalProvider(LocalMakiColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MakiTypography,
            content = content
        )
    }
}
