package com.deeper.gamedesk.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection

/** Semantic colors that Material's scheme does not cover (status indicators, elevated cards). */
@Immutable
data class GameDeskColors(
    val success: Color,
    val warning: Color,
    val danger: Color,
    val info: Color,
    val cardBorder: Color,
    val surfaceElevated: Color,
)

private val DarkTokens = GameDeskColors(
    success = Palette.Green500,
    warning = Palette.Amber500,
    danger = Palette.Red500,
    info = Palette.Blue500,
    cardBorder = Palette.Night600,

    surfaceElevated = Palette.Night700,
)

private val LightTokens = GameDeskColors(
    success = Color(0xFF15803D),
    warning = Color(0xFFB45309),
    danger = Color(0xFFB91C1C),
    info = Color(0xFF1D4ED8),
    cardBorder = Palette.Cloud200,
    surfaceElevated = Palette.Cloud100,
)

private val LocalTokens = staticCompositionLocalOf { DarkTokens }

object GameDeskTokens {
    val colors: GameDeskColors
        @Composable
        @ReadOnlyComposable
        get() = LocalTokens.current
}

private val DarkScheme = darkColorScheme(
    primary = Palette.Violet500,
    onPrimary = Color.White,
    primaryContainer = Palette.Night600,
    onPrimaryContainer = Palette.Violet300,
    secondary = Palette.Cyan400,
    onSecondary = Palette.Night900,
    background = Palette.Night900,
    onBackground = Palette.TextHigh,
    surface = Palette.Night800,
    onSurface = Palette.TextHigh,

    surfaceVariant = Palette.Night700,
    onSurfaceVariant = Palette.TextMedium,
    outline = Palette.Night600,
    error = Palette.Red500,
    onError = Color.White,
)

private val LightScheme = lightColorScheme(
    primary = Palette.Violet700,
    onPrimary = Color.White,
    primaryContainer = Palette.Cloud200,
    onPrimaryContainer = Palette.Violet700,
    secondary = Color(0xFF0E7490),
    onSecondary = Color.White,
    background = Palette.Cloud50,
    onBackground = Palette.Ink900,
    surface = Palette.Cloud100,
    onSurface = Palette.Ink900,
    surfaceVariant = Palette.Cloud200,
    onSurfaceVariant = Palette.Ink500,
    outline = Palette.Cloud200,
    error = Color(0xFFB91C1C),
    onError = Color.White,
)

/**
 * The app is Arabic-only, so the layout direction is forced to RTL regardless of the device language.
 * Dark is the default look; the light option will be wired to the settings screen later.
 */
@Composable
fun GameDeskTheme(
    darkTheme: Boolean = true,

    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalTokens provides if (darkTheme) DarkTokens else LightTokens,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            typography = GameDeskTypography,
            shapes = GameDeskShapes,
            content = content,
        )
    }
}
