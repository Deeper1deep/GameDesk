package com.deeper.gamedesk.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.WindowCompat

/** Semantic colors that Material's scheme does not cover (status indicators, live cards, charts). */
@Immutable
data class GameDeskColors(
    val success: Color,
    val warning: Color,
    val danger: Color,
    val info: Color,
    val cardBorder: Color,
    val surfaceElevated: Color,
    /** Solid red for filled destructive buttons: white text on it passes 4.5:1. */
    val dangerSolid: Color,

    /** Violet that stays readable as text or an icon on every surface of the theme. */
    val accentText: Color,
    /** Hints and disabled-looking text that must still be readable. */
    val textMuted: Color,
    /** A faint violet wash behind things that are live, such as a running station. */
    val liveWash: Color,
    /** Distinct series colors for charts and breakdown bars. */
    val chart: List<Color>,
)

internal val DarkTokens = GameDeskColors(
    success = Palette.DarkSuccess,
    warning = Palette.DarkWarning,
    danger = Palette.DarkDanger,
    info = Palette.DarkInfo,
    cardBorder = Palette.DarkBorder,
    surfaceElevated = Palette.DarkSurfaceHighest,
    dangerSolid = Palette.DarkDangerSolid,
    accentText = Palette.DarkAccentText,
    textMuted = Palette.DarkTextMuted,
    liveWash = Palette.DarkPrimary.copy(alpha = 0.12f),
    chart = Palette.DarkChart,
)

internal val LightTokens = GameDeskColors(
    success = Palette.LightSuccess,
    warning = Palette.LightWarning,
    danger = Palette.LightDanger,
    info = Palette.LightInfo,
    cardBorder = Palette.LightBorder,
    surfaceElevated = Palette.LightSurface,
    dangerSolid = Palette.LightDangerSolid,

    accentText = Palette.LightAccentText,
    textMuted = Palette.LightTextMuted,
    liveWash = Palette.LightPrimary.copy(alpha = 0.08f),
    chart = Palette.LightChart,
)

private val LocalTokens = staticCompositionLocalOf { DarkTokens }

object GameDeskTokens {
    val colors: GameDeskColors
        @Composable
        @ReadOnlyComposable
        get() = LocalTokens.current
}

internal val DarkScheme: ColorScheme = darkColorScheme(
    primary = Palette.DarkPrimary,
    onPrimary = Color.White,
    primaryContainer = Palette.DarkPrimaryContainer,
    onPrimaryContainer = Palette.DarkOnPrimaryContainer,
    inversePrimary = Palette.LightPrimary,
    secondary = Palette.DarkSecondary,
    onSecondary = Palette.DarkBackground,
    secondaryContainer = Color(0xFF0F3A44),
    onSecondaryContainer = Color(0xFFBDF1F8),
    tertiary = Palette.DarkInfo,
    onTertiary = Palette.DarkBackground,
    background = Palette.DarkBackground,
    onBackground = Palette.DarkTextHigh,
    surface = Palette.DarkSurface,
    onSurface = Palette.DarkTextHigh,
    surfaceVariant = Palette.DarkSurfaceHigh,

    onSurfaceVariant = Palette.DarkTextMedium,
    // No tonal tint: depth is expressed by the surface ladder, so Surface elevation stays flat.
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFFE6E9F4),
    inverseOnSurface = Palette.LightTextHigh,
    error = Palette.DarkDanger,
    onError = Palette.DarkBackground,
    errorContainer = Color(0xFF45202A),
    onErrorContainer = Color(0xFFFFD9D9),
    outline = Palette.DarkOutline,
    outlineVariant = Palette.DarkBorder,
    scrim = Color.Black,
    surfaceBright = Palette.DarkSurfaceHighest,
    surfaceDim = Palette.DarkBackground,
    surfaceContainerLowest = Palette.DarkBackground,
    surfaceContainerLow = Palette.DarkSurfaceLow,
    surfaceContainer = Palette.DarkSurface,
    surfaceContainerHigh = Palette.DarkSurfaceHigh,
    surfaceContainerHighest = Palette.DarkSurfaceHighest,
)

internal val LightScheme: ColorScheme = lightColorScheme(
    primary = Palette.LightPrimary,
    onPrimary = Color.White,
    primaryContainer = Palette.LightPrimaryContainer,
    onPrimaryContainer = Palette.LightOnPrimaryContainer,
    inversePrimary = Palette.DarkAccentText,
    secondary = Palette.LightSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3F0F6),
    onSecondaryContainer = Color(0xFF053A48),
    tertiary = Palette.LightInfo,

    onTertiary = Color.White,
    background = Palette.LightBackground,
    onBackground = Palette.LightTextHigh,
    surface = Palette.LightSurface,
    onSurface = Palette.LightTextHigh,
    surfaceVariant = Palette.LightSurfaceHigh,
    onSurfaceVariant = Palette.LightTextMedium,
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFF1F2740),
    inverseOnSurface = Palette.DarkTextHigh,
    error = Palette.LightDanger,
    onError = Color.White,
    errorContainer = Color(0xFFFDE3E3),
    onErrorContainer = Color(0xFF7F1010),
    outline = Palette.LightOutline,
    outlineVariant = Palette.LightBorder,
    scrim = Color.Black,
    surfaceBright = Palette.LightSurface,
    surfaceDim = Palette.LightSurfaceHighest,
    surfaceContainerLowest = Palette.LightSurface,
    surfaceContainerLow = Palette.LightSurfaceLow,
    surfaceContainer = Palette.LightSurface,
    surfaceContainerHigh = Palette.LightSurfaceHigh,
    surfaceContainerHighest = Palette.LightSurfaceHighest,
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}


/**
 * The app is Arabic-only, so the layout direction is forced to RTL regardless of the device language.
 * Dark is the default look; the choice in settings switches to the light theme. The status and
 * navigation bar icons follow the app theme, not the phone's, so they never vanish into the bars.
 */
@Composable
fun GameDeskTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }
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
