package com.deeper.gamedesk.ui.brand

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.receipt.InvoiceFonts
import com.deeper.gamedesk.receipt.InvoicePainter
import com.deeper.gamedesk.receipt.ReceiptCsvHeaders
import com.deeper.gamedesk.receipt.ReceiptKind
import com.deeper.gamedesk.receipt.ReceiptLabels
import com.deeper.gamedesk.receipt.ReceiptLine
import com.deeper.gamedesk.receipt.ReceiptModel
import com.deeper.gamedesk.receipt.invoiceContent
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
 * Real renderings of the redesigned invoice, written to app/build/screenshots:
 *  - `invoice-preview-*`: the on-screen card (the real [ReceiptActionsCard]) in dark and light;
 *  - `invoice-pdf-*`: the PDF pages, drawn by the very [InvoicePainter] the PDF writer uses, onto
 *    a bitmap (Robolectric cannot rasterise a written PDF back, so the drawing code is captured
 *    directly).
 * Data is built from [ReceiptModel] exactly as the app does; nothing here is hard-coded layout.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h2600dp-xhdpi")
class InvoiceScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val labels = ReceiptLabels(
        sessionTitle = "إيصال جلسة",
        saleTitle = "إيصال بيع",
        subtotal = "المجموع الفرعي",
        discount = "الخصم",
        tip = "البقشيش",
        total = "الإجمالي",
        paymentMethod = "طريقة الدفع",
        customer = "العميل",
        points = "النقاط",
        itemHeader = "البند",
        quantityHeader = "الكمية",
        amountHeader = "المبلغ",
        dateLabel = "التاريخ",
        sessionReferenceLabel = "الجهاز",
        saleReferenceLabel = "رقم الإيصال",
        thanks = "شكراً لزيارتكم",
    )
    private val csv = ReceiptCsvHeaders("a", "b", "c", "d", "e", "f", "g", "h", "i")

    private val session = ReceiptModel(
        shopName = "مركز الأبطال للألعاب",
        dateTimeMillis = 1_765_800_000_000L,
        kind = ReceiptKind.SESSION,
        reference = "PS5-1",
        lines = listOf(
            ReceiptLine("وقت اللعب 01:30:00", 1, Money(4500L)),
            ReceiptLine("بيبسي", 2, Money(3000L)),
            ReceiptLine("شيبسي", 1, Money(1000L)),
            ReceiptLine("Indomie Chicken", 3, Money(4500L)),
        ),
        subtotal = Money(13_000L),
        discount = Money(500L),
        tip = Money(500L),
        total = Money(13_000L),
        paymentMethod = PaymentMethod.CASH,
        customerName = "أحمد محمد",
        points = 120,
    )

    private val longSale = ReceiptModel(
        shopName = "مركز الأبطال العالمي للألعاب الإلكترونية والترفيه العائلي بالقاهرة الجديدة",
        dateTimeMillis = 1_765_800_000_000L,
        kind = ReceiptKind.SALE,
        reference = "#1042",
        lines = listOf(
            ReceiptLine("مشروب طاقة بنكهة الفواكه الاستوائية المختلطة حجم عائلي كبير جداً مع ثلج إضافي وقشة", 2, Money(12_000L)),
            ReceiptLine("اشتراك شهري مفتوح لجميع الأجهزة والبطولات الأسبوعية الخاصة بالأعضاء المميزين", 1, Money(25_000L)),
            ReceiptLine("Supercalifragilisticexpialidocious_VeryLongProductCode_2026_EXTRA", 1, Money(500L)),
        ),
        subtotal = Money(37_500L),
        discount = Money(0L),
        tip = Money(0L),
        total = Money(37_500L),
        paymentMethod = null,
        customerName = "عبد الرحمن بن محمد الشريف الأنصاري المصري",
        points = null,
    )

    private val manyItems = ReceiptModel(
        shopName = "مركز الأبطال للألعاب",
        dateTimeMillis = 1_765_800_000_000L,
        kind = ReceiptKind.SALE,
        reference = "#2001",
        lines = (1..34).map { ReceiptLine("منتج رقم $it", (it % 3) + 1, Money(1_000L * it)) },
        subtotal = Money(595_000L),
        discount = Money(5_000L),
        tip = Money(0L),
        total = Money(590_000L),
        paymentMethod = PaymentMethod.CASH,
        customerName = "سارة",
        points = 40,
    )

    // ---- the end-of-session sheet ----------------------------------------------------------

    @Test fun sheetDark() = sheet(dark = true, name = "invoice-sheet-dark")
    @Test fun sheetLight() = sheet(dark = false, name = "invoice-sheet-light")

    /**
     * The sheet shown when a session ends, over a stand-in screen (the real Home needs the whole
     * database harness): the screen must stay visible, dimmed, behind a short sheet of buttons.
     */
    private fun sheet(dark: Boolean, name: String) {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                GameDeskTheme(darkTheme = dark) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            .padding(16.dp),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
                    ) {
                        com.deeper.gamedesk.ui.common.FinancialHeroCard(
                            title = "ملخص اليوم",
                            primaryLabel = "الإيراد",
                            primaryValue = "1,250 ج.م",
                            secondaryLabel = "المحصّل",
                            secondaryValue = "980 ج.م",
                            footnote = null,
                        )
                        com.deeper.gamedesk.ui.common.GDButton(text = "بدء جلسة", onClick = {}, modifier = Modifier.fillMaxWidth())
                    }
                    ReceiptActionsSheet(
                        model = session,
                        labels = labels,
                        paymentMethodLabel = "نقدي",
                        symbol = "ج.م",
                        csvHeaders = csv,
                        onDismiss = {},
                    )
                }
            }
        }
        repeat(8) {
            compose.waitForIdle()
            Thread.sleep(150)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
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
        save(name, bitmap)
    }

    // ---- PDF pages -------------------------------------------------------------------------

    @Test fun pdfSession() { pdf(session, logo = true, name = "invoice-pdf-session") }
    @Test fun pdfLongSale() { pdf(longSale, logo = false, name = "invoice-pdf-long-sale") }

    @Test
    fun pdfManyItemsPaginates() {
        val pages = pdf(manyItems, logo = true, name = "invoice-pdf-many")
        assertTrue("34 rows should need more than one page, got $pages", pages > 1)
    }

    @Test
    fun shortInvoiceIsOnePage() {
        val painter = painter(session, logo = false)
        assertEquals(1, painter.pageCount)
    }

    private fun painter(model: ReceiptModel, logo: Boolean): InvoicePainter {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val bitmap = if (logo) {
            Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also {
                val c = Canvas(it)
                c.drawColor(AColor.parseColor("#FFEDE7FF"))
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.parseColor("#FF5B3DF5") }
                c.drawCircle(80f, 80f, 58f, p)
            }
        } else {
            null
        }
        val content = invoiceContent(model, labels, if (model.paymentMethod != null) "نقدي" else null, "ج.م")
        return InvoicePainter(InvoiceFonts.load(context), content, bitmap)
    }

    private fun pdf(model: ReceiptModel, logo: Boolean, name: String): Int {
        val painter = painter(model, logo)
        val scale = 1.4f
        for (i in 0 until painter.pageCount) {
            val bmp = Bitmap.createBitmap(
                (InvoicePainter.PAGE_W * scale).toInt(),
                (InvoicePainter.PAGE_H * scale).toInt(),
                Bitmap.Config.ARGB_8888,
            )
            val canvas = Canvas(bmp)
            canvas.scale(scale, scale)
            painter.drawPage(canvas, i, if (painter.pageCount > 1) "صفحة ${i + 1} من ${painter.pageCount}" else null)
            save("$name-p${i + 1}", bmp)
        }
        return painter.pageCount
    }

    private fun save(name: String, bitmap: Bitmap) {
        val colours = HashSet<Int>()
        for (x in 0 until bitmap.width step 5) for (y in 0 until bitmap.height step 5) colours.add(bitmap.getPixel(x, y))
        assertTrue("$name looks blank (${colours.size} colours)", colours.size > 6)
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
