package com.deeper.gamedesk.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Raw palette. Screens must use [GameDeskTokens] / MaterialTheme, never these directly.
 *
 * Dark is a blue-tinted near-black ladder: depth comes from lighter surfaces, not shadows.
 * Every text/background pair that the app really uses is asserted in ThemeContrastTest.
 */
internal object Palette {
    // ---- Dark ----------------------------------------------------------------------------
    val DarkBackground = Color(0xFF0B0F1A)
    val DarkSurfaceLow = Color(0xFF0F1524)
    val DarkSurface = Color(0xFF131A2B)
    val DarkSurfaceHigh = Color(0xFF1B2540)
    val DarkSurfaceHighest = Color(0xFF222D47)
    val DarkBorder = Color(0xFF2A3556)
    val DarkOutline = Color(0xFF5F6B92)
    val DarkTextHigh = Color(0xFFF5F7FC)
    val DarkTextMedium = Color(0xFFA7B0C8)
    val DarkTextMuted = Color(0xFF8E98B5)

    val DarkPrimary = Color(0xFF6F52FF)
    val DarkPrimaryContainer = Color(0xFF2B2A5E)
    val DarkOnPrimaryContainer = Color(0xFFCFC6FF)
    val DarkAccentText = Color(0xFFB7A6FF)
    val DarkSecondary = Color(0xFF26C6DA)

    val DarkSuccess = Color(0xFF22C55E)
    val DarkWarning = Color(0xFFF5A623)
    val DarkDanger = Color(0xFFF98B8B)

    val DarkInfo = Color(0xFF66A9FB)
    val DarkDangerSolid = Color(0xFFDC2626)

    // ---- Light ---------------------------------------------------------------------------
    val LightBackground = Color(0xFFF4F6FB)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceLow = Color(0xFFF8F9FD)
    val LightSurfaceHigh = Color(0xFFECEFF7)
    val LightSurfaceHighest = Color(0xFFE3E7F2)
    val LightBorder = Color(0xFFD9DEEC)
    val LightOutline = Color(0xFF7B84A0)
    val LightTextHigh = Color(0xFF121829)
    val LightTextMedium = Color(0xFF4A5472)
    val LightTextMuted = Color(0xFF5E6883)

    val LightPrimary = Color(0xFF5B3DF5)
    val LightPrimaryContainer = Color(0xFFE7E1FF)
    val LightOnPrimaryContainer = Color(0xFF3A22B8)
    val LightAccentText = Color(0xFF4A2FD6)
    val LightSecondary = Color(0xFF0B6A83)

    val LightSuccess = Color(0xFF136C33)
    val LightWarning = Color(0xFF9A4A07)
    val LightDanger = Color(0xFFB91C1C)
    val LightInfo = Color(0xFF1D4ED8)
    val LightDangerSolid = Color(0xFFB91C1C)

    // ---- Money panel: the one deep-violet surface of the app, identical in both themes ----
    val HeroTop = Color(0xFF4527C9)
    val HeroBottom = Color(0xFF1D1452)
    val HeroText = Color(0xFFFFFFFF)
    val HeroTextSoft = Color(0xFFD5CEFF)
    val HeroAccent = Color(0xFF5CE1F0)

    // ---- Chart series (distinct hues, each readable on its theme's card surface) ----------
    val DarkChart = listOf(
        Color(0xFF8B73FF),
        Color(0xFF26C6DA),
        Color(0xFF22C55E),

        Color(0xFFF5A623),
        Color(0xFFF472B6),
        Color(0xFF66A9FB),
    )
    val LightChart = listOf(
        Color(0xFF5B3DF5),
        Color(0xFF0B6A83),
        Color(0xFF136C33),
        Color(0xFF9A4A07),
        Color(0xFFBE185D),
        Color(0xFF1D4ED8),
    )
}
