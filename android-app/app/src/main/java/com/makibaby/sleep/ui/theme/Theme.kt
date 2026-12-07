package com.makibaby.sleep.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val MakiLightColorScheme = lightColorScheme(
    primary = MidnightBlue,
    onPrimary = PureWhite,
    primaryContainer = SoftPastelBlue,
    onPrimaryContainer = MidnightBlue,
    secondary = WarmBeige,
    onSecondary = MidnightBlue,
    background = CreamCanvas,
    onBackground = MidnightBlue,
    surface = PureWhite,
    onSurface = MidnightBlue,
    surfaceVariant = WarmBeige,
    onSurfaceVariant = MutedSlate
)

@Composable
fun MakiBabySleepTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MakiLightColorScheme,
        typography = MakiTypography,
        content = content
    )
}
