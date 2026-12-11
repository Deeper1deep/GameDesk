package com.deeper.gamedesk.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the readability of both themes: every text and status colour the app really draws on a
 * surface must reach WCAG AA (4.5:1 for text, 3:1 for control outlines).
 */
class ThemeContrastTest {

    private fun channel(value: Float): Double {
        val c = value.toDouble()
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(c: Color): Double =
        0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    private fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** [fg] drawn at [alpha] over [bg]: how a status pill's tinted background looks. */
    private fun over(fg: Color, bg: Color, alpha: Float) = Color(
        red = fg.red * alpha + bg.red * (1 - alpha),

        green = fg.green * alpha + bg.green * (1 - alpha),
        blue = fg.blue * alpha + bg.blue * (1 - alpha),
    )

    private fun assertAtLeast(minimum: Double, label: String, fg: Color, bg: Color) {
        val actual = ratio(fg, bg)
        assertTrue("$label: contrast $actual is below $minimum", actual >= minimum)
    }

    private fun check(name: String, scheme: ColorScheme, tokens: GameDeskColors) {
        val surfaces = listOf(scheme.background, scheme.surface, scheme.surfaceVariant, tokens.surfaceElevated)
        surfaces.forEachIndexed { i, surface ->
            val at = "$name surface#$i"
            assertAtLeast(4.5, "$at text", scheme.onSurface, surface)
            assertAtLeast(4.5, "$at secondary text", scheme.onSurfaceVariant, surface)
            assertAtLeast(4.5, "$at muted text", tokens.textMuted, surface)
            assertAtLeast(4.5, "$at accent text", tokens.accentText, surface)
            assertAtLeast(4.5, "$at secondary accent", scheme.secondary, surface)
            listOf(
                "success" to tokens.success,
                "warning" to tokens.warning,
                "danger" to tokens.danger,
                "info" to tokens.info,
            ).forEach { (status, color) ->
                assertAtLeast(4.5, "$at $status", color, surface)
                assertAtLeast(4.5, "$at $status pill", color, over(color, surface, 0.10f))
            }
        }
        assertAtLeast(4.5, "$name primary button", scheme.onPrimary, scheme.primary)
        assertAtLeast(4.5, "$name danger button", Color.White, tokens.dangerSolid)
        assertAtLeast(4.5, "$name secondary button", scheme.onPrimaryContainer, scheme.primaryContainer)
        assertAtLeast(3.0, "$name outline on background", scheme.outline, scheme.background)

        assertAtLeast(3.0, "$name outline on card", scheme.outline, scheme.surface)
    }

    @Test
    fun darkThemeIsReadable() = check("dark", DarkScheme, DarkTokens)

    @Test
    fun lightThemeIsReadable() = check("light", LightScheme, LightTokens)

    @Test
    fun bothThemesProvideTheSameNumberOfChartColours() {
        assertEquals(DarkTokens.chart.size, LightTokens.chart.size)
        assertTrue(DarkTokens.chart.toSet().size == DarkTokens.chart.size)
    }

    @Test
    fun windowClassesFollowTheWidth() {
        assertEquals(WindowClass.COMPACT, windowClassFor(360))
        assertEquals(WindowClass.COMPACT, windowClassFor(599))
        assertEquals(WindowClass.MEDIUM, windowClassFor(600))
        assertEquals(WindowClass.MEDIUM, windowClassFor(839))
        assertEquals(WindowClass.EXPANDED, windowClassFor(840))
    }
}
