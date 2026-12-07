package com.deeper.gamedesk.ui.theme

import androidx.compose.ui.graphics.Color

/** Raw palette. Screens must use [GameDeskTokens] / MaterialTheme, never these directly. */
internal object Palette {
    // Dark surfaces
    val Night900 = Color(0xFF0B0F1A)
    val Night800 = Color(0xFF131A2B)
    val Night700 = Color(0xFF1B2540)
    val Night600 = Color(0xFF26335A)

    // Brand
    val Violet500 = Color(0xFF7C5CFF)
    val Violet300 = Color(0xFFB7A6FF)
    val Cyan400 = Color(0xFF22D3EE)

    // Status
    val Green500 = Color(0xFF22C55E)
    val Amber500 = Color(0xFFF59E0B)
    val Red500 = Color(0xFFEF4444)
    val Blue500 = Color(0xFF3B82F6)

    // Text on dark
    val TextHigh = Color(0xFFF3F5FB)
    val TextMedium = Color(0xFFA7B0C8)

    // Light surfaces
    val Cloud50 = Color(0xFFF5F6FB)
    val Cloud100 = Color(0xFFFFFFFF)
    val Cloud200 = Color(0xFFE6E9F4)
    val Ink900 = Color(0xFF141A2E)

    val Ink500 = Color(0xFF4A5472)
    val Violet700 = Color(0xFF5B3DF5)
}
