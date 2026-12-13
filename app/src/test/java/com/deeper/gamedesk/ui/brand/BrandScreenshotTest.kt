package com.deeper.gamedesk.ui.brand

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.FinancialHeroCard
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GameDeskLockup
import com.deeper.gamedesk.ui.common.GameDeskMark
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.theme.GameDeskTheme
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the shared design-system pieces (brand mark and lockup, status pills, buttons, the
 * financial hero card, an empty state) in dark and light, RTL, and writes real PNGs to
 * app/build/screenshots. CI uploads them so the actual rendering can be reviewed. Each test also
 * asserts that something was really drawn, so a blank render fails.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class BrandScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun darkShowcase() = capture(dark = true, name = "design-system-dark")

    @Test
    fun lightShowcase() = capture(dark = false, name = "design-system-light")

    private fun capture(dark: Boolean, name: String) {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                GameDeskTheme(darkTheme = dark) { Showcase() }
            }
        }
        compose.waitForIdle()
        // PixelCopy (captureToImage) never completes under Robolectric, so draw the window's view
        // tree into a bitmap directly.
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(
            view.width.coerceAtLeast(1),
            view.height.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        view.draw(Canvas(bitmap))
        assertTrue("render is empty", bitmap.width > 0 && bitmap.height > 0)

        // A blank or single-colour render means nothing was drawn.
        val colours = HashSet<Int>()
        for (x in 0 until bitmap.width step 7) for (y in 0 until bitmap.height step 7) {
            colours.add(bitmap.getPixel(x, y))
        }
        assertTrue("render looks blank (${colours.size} colours)", colours.size > 8)

        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Composable
    private fun Showcase() {
        Column(
            modifier = Modifier
                .width(411.dp)
                .background(MaterialTheme.colorScheme.background)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            GameDeskLockup()
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GameDeskMark(size = 64.dp)
                GameDeskMark(size = 32.dp)
                GameDeskMark(size = 16.dp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(text = "متاح", color = GameDeskTokens.colors.success)
                StatusPill(text = "يعمل", color = GameDeskTokens.colors.accentText)
                StatusPill(text = "متوقف", color = GameDeskTokens.colors.warning)
                StatusPill(text = "صيانة", color = GameDeskTokens.colors.danger)
            }
            FinancialHeroCard(
                title = "ملخص اليوم",
                primaryLabel = "الإيراد",
                primaryValue = "1,250 ج.م",
                secondaryLabel = "المحصّل",
                secondaryValue = "980 ج.م",
                footnote = "الفرق هو رصيد غير مدفوع",
            )
            GDButton(text = "بدء جلسة", onClick = {}, modifier = Modifier.fillMaxWidth())
            GDButton(
                text = "إنهاء الجلسة",
                onClick = {},
                style = GDButtonStyle.OUTLINE,
                modifier = Modifier.fillMaxWidth(),
            )
            EmptyState(
                icon = Icons.Rounded.Person,
                title = "لا يوجد عملاء",
                message = "أضف أول عميل ليظهر هنا.",
            )
        }
    }
}
