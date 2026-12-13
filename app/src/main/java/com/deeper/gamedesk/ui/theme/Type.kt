package com.deeper.gamedesk.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp

/**
 * Arabic letters must never get extra letter spacing: it breaks the joining between letters.
 * Line heights are generous (about 1.5x) because Arabic marks need the room. The system font is
 * used on purpose: it needs no download and always has Arabic glyphs.
 */
private fun style(size: Int, line: Int, weight: FontWeight) = TextStyle(
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = 0.sp,
)

val GameDeskTypography = Typography(
    displayLarge = style(40, 52, FontWeight.Bold),
    displayMedium = style(34, 44, FontWeight.Bold),
    displaySmall = style(30, 40, FontWeight.Bold),
    headlineLarge = style(28, 38, FontWeight.Bold),
    // Screen headings.
    headlineMedium = style(24, 34, FontWeight.Bold),
    headlineSmall = style(20, 30, FontWeight.Bold),
    // Card titles, section headings, button labels.
    titleLarge = style(18, 28, FontWeight.Bold),
    titleMedium = style(16, 24, FontWeight.SemiBold),

    titleSmall = style(14, 22, FontWeight.SemiBold),
    bodyLarge = style(16, 26, FontWeight.Normal),
    bodyMedium = style(14, 22, FontWeight.Normal),
    // Helper text.
    bodySmall = style(12, 18, FontWeight.Normal),
    // Status labels.
    labelLarge = style(14, 20, FontWeight.SemiBold),
    // Input labels.
    labelMedium = style(12, 16, FontWeight.SemiBold),
    labelSmall = style(11, 16, FontWeight.Medium),
)

/**
 * Styles for numbers. Money uses tabular figures so columns line up; timers use a monospaced face
 * and are always left-to-right, so "12:05:09" never flips inside right-to-left text.
 */
object GDText {
    private val figures = TextStyle(letterSpacing = 0.sp, fontFeatureSettings = "tnum")

    /** The one big financial number of a screen. */
    val figureHero = figures.copy(fontSize = 34.sp, lineHeight = 44.sp, fontWeight = FontWeight.ExtraBold)

    /** Financial figures inside cards and summaries. */
    val figure = figures.copy(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)

    /** Amounts inside list rows. */
    val figureSmall = figures.copy(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)

    /** The session timer on a station card: readable from across the counter. */
    val timerHero = TextStyle(
        fontSize = 40.sp,
        lineHeight = 48.sp,

        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        letterSpacing = 0.sp,
        textDirection = TextDirection.Ltr,
    )

    /** The timer in dense places (lists, dialogs). */
    val timerCompact = timerHero.copy(fontSize = 24.sp, lineHeight = 32.sp)
}
