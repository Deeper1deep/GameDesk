package com.deeper.gamedesk.ui.brand

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.receipt.ReceiptCsvHeaders
import com.deeper.gamedesk.receipt.ReceiptKind
import com.deeper.gamedesk.receipt.ReceiptLabels
import com.deeper.gamedesk.receipt.ReceiptLine
import com.deeper.gamedesk.receipt.ReceiptModel
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.FinancialHeroCard
import com.deeper.gamedesk.ui.receipt.ReceiptActionsSheet
import com.deeper.gamedesk.ui.theme.GameDeskTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The end-of-session sheet on a phone-sized screen: how it looks (screenshots) and what a screen
 * reader / switch user gets (semantics checks: every control is a labelled, enabled button at
 * least 48dp, and the invoice itself is not on screen).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class InvoiceSheetTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val labels = ReceiptLabels(
        sessionTitle = "إيصال جلسة", saleTitle = "إيصال بيع", subtotal = "المجموع الفرعي",
        discount = "الخصم", tip = "البقشيش", total = "الإجمالي", paymentMethod = "طريقة الدفع",
        customer = "العميل", points = "النقاط",
    )
    private val csv = ReceiptCsvHeaders("a", "b", "c", "d", "e", "f", "g", "h", "i")
    private val model = ReceiptModel(
        shopName = "مركز الأبطال للألعاب",
        dateTimeMillis = 1_765_800_000_000L,
        kind = ReceiptKind.SESSION,
        reference = "PS5-1",
        lines = listOf(ReceiptLine("وقت اللعب", 1, Money(4500L))),
        subtotal = Money(4500L), discount = Money(0L), tip = Money(0L), total = Money(4500L),
        paymentMethod = PaymentMethod.CASH, customerName = null,
    )
    private var dismissed = 0

    private fun show(dark: Boolean) {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                GameDeskTheme(darkTheme = dark) {
                    Column(
                        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        FinancialHeroCard(
                            title = "ملخص اليوم", primaryLabel = "الإيراد", primaryValue = "1,250 ج.م",
                            secondaryLabel = "المحصّل", secondaryValue = "980 ج.م",
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GDButton(text = "PS5-1", onClick = {}, modifier = Modifier.weight(1f))
                            GDButton(text = "PS5-2", onClick = {}, modifier = Modifier.weight(1f))
                        }
                        GDButton(text = "بدء جلسة", onClick = {}, modifier = Modifier.fillMaxWidth())
                    }
                    ReceiptActionsSheet(
                        model = model, labels = labels, paymentMethodLabel = "نقدي", symbol = "ج.م",
                        csvHeaders = csv, onDismiss = { dismissed++ },
                    )
                }
            }
        }
        repeat(8) {
            compose.waitForIdle()
            Thread.sleep(150)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
    }

    private fun capture(name: String) {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        view.draw(canvas)
        val wmg = Class.forName("android.view.WindowManagerGlobal")
        val instance = wmg.getMethod("getInstance").invoke(null)
        val field = wmg.getDeclaredField("mViews").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val roots = (field.get(instance) as List<android.view.View>).filter { it !== view && it.width > 0 && it.height > 0 }
        assertTrue("the sheet did not open", roots.isNotEmpty())
        roots.last().draw(canvas)
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun sheetDark() { show(true); capture("invoice-sheet-dark") }
    @Test fun sheetLight() { show(false); capture("invoice-sheet-light") }

    @Test
    fun everyControlIsALabelledEnabledButtonOfAtLeast48dp() {
        show(false)
        for (label in listOf("طباعة", "مشاركة PDF", "تصدير CSV")) {
            compose.onNodeWithText(label)
                .assertHasClickAction().assertIsEnabled()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        compose.onNodeWithContentDescription("إغلاق")
            .assertHasClickAction().assertIsEnabled()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun theInvoiceItselfIsNotOnScreen() {
        show(false)
        compose.onAllNodesWithText("مركز الأبطال للألعاب").assertCountEquals(0)
        compose.onAllNodesWithText("وقت اللعب", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("الإجمالي").assertCountEquals(0)
    }

    @Test
    fun closeButtonDismisses() {
        show(false)
        compose.onNodeWithContentDescription("إغلاق").performClick()
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }
}
