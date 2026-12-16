package com.deeper.gamedesk

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.CancellationSignal
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.receipt.ReceiptKind
import com.deeper.gamedesk.receipt.ReceiptLabels
import com.deeper.gamedesk.receipt.ReceiptLine
import com.deeper.gamedesk.receipt.ReceiptModel
import com.deeper.gamedesk.receipt.ReceiptPdf
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The invoice on a real emulator: the real PdfDocument write, the PDF read back by PdfRenderer,
 * the share intent through the FileProvider, the real share sheet, and the real print framework
 * driving our print adapter. Evidence (page PNGs, screenshots, notes) is written to the app's
 * external files dir and copied to /data/local/tmp/invoice for the workflow to pull.
 */
@RunWith(AndroidJUnit4::class)
class InvoiceDeviceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var out: File
    private val notes = StringBuilder()

    private val labels = ReceiptLabels(
        sessionTitle = "إيصال جلسة", saleTitle = "إيصال بيع", subtotal = "المجموع الفرعي",
        discount = "الخصم", tip = "البقشيش", total = "الإجمالي", paymentMethod = "طريقة الدفع",
        customer = "العميل", points = "النقاط", itemHeader = "البند", quantityHeader = "الكمية",
        amountHeader = "المبلغ", dateLabel = "التاريخ", sessionReferenceLabel = "الجهاز",
        saleReferenceLabel = "رقم الإيصال", thanks = "شكراً لزيارتكم",
    )

    private val session = ReceiptModel(
        shopName = "مركز الأبطال للألعاب", dateTimeMillis = 1_765_800_000_000L,
        kind = ReceiptKind.SESSION, reference = "PS5-1",
        lines = listOf(
            ReceiptLine("وقت اللعب 01:30:00", 1, Money(4500L)),
            ReceiptLine("بيبسي", 2, Money(3000L)),
            ReceiptLine("Indomie Chicken", 3, Money(4500L)),
        ),
        subtotal = Money(12_000L), discount = Money(500L), tip = Money(500L), total = Money(12_000L),
        paymentMethod = PaymentMethod.CASH, customerName = "أحمد محمد", points = 120,
    )

    private val many = ReceiptModel(
        shopName = "مركز الأبطال للألعاب", dateTimeMillis = 1_765_800_000_000L,
        kind = ReceiptKind.SALE, reference = "#2001",
        lines = (1..34).map { ReceiptLine("منتج رقم $it", (it % 3) + 1, Money(1_000L * it)) },
        subtotal = Money(595_000L), discount = Money(5_000L), tip = Money(0L), total = Money(590_000L),
        paymentMethod = PaymentMethod.CASH, customerName = "سارة", points = 40,
    )

    @Before
    fun setUp() {
        out = File(context.getExternalFilesDir(null), "invoice").apply { mkdirs() }
    }

    @After
    fun export() {
        File(out, "notes-${System.nanoTime()}.txt").writeText(notes.toString())
        device.executeShellCommand("mkdir -p /data/local/tmp/invoice")
        device.executeShellCommand("cp -r ${out.absolutePath}/. /data/local/tmp/invoice/")
        device.executeShellCommand("chmod -R a+rX /data/local/tmp/invoice")
    }

    private fun note(text: String) {
        notes.appendLine(text)
    }

    private fun render(model: ReceiptModel, name: String): File {
        val file = ReceiptPdf.renderPdf(context, model, labels, "نقدي", "ج.م")
        note("$name: wrote ${file.name}, ${file.length()} bytes")
        return file
    }

    /** Rasterises every page of [file] with the platform PdfRenderer; returns the page bitmaps. */
    private fun pages(file: File, name: String): List<Bitmap> {
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        PdfRenderer(pfd).use { renderer ->
            return (0 until renderer.pageCount).map { i ->
                renderer.openPage(i).use { page ->
                    val bmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    File(out, "$name-p${i + 1}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    note("$name page ${i + 1}: ${page.width}x${page.height} pt")
                    bmp
                }
            }
        }
    }

    private fun distinctColours(bmp: Bitmap): Int {
        val set = HashSet<Int>()
        for (x in 0 until bmp.width step 6) for (y in 0 until bmp.height step 6) set.add(bmp.getPixel(x, y))
        return set.size
    }

    @Test
    fun realPdfIsWrittenAndRendersBack() {
        val file = render(session, "session")
        val head = file.inputStream().use { it.readNBytes(5).decodeToString() }
        assertEquals("%PDF-", head)
        val bitmaps = pages(file, "session")
        assertEquals(1, bitmaps.size)
        assertTrue("page looks blank", distinctColours(bitmaps[0]) > 10)
        // The purple top band is drawn on every page.
        val band = bitmaps[0].getPixel(bitmaps[0].width / 2, 6)
        assertTrue("top band is not purple: #${Integer.toHexString(band)}", Color.blue(band) > 200 && Color.red(band) < 140)
    }

    @Test
    fun longInvoicePaginatesAndTotalsAreNotAlone() {
        val file = render(many, "many")
        val bitmaps = pages(file, "many")
        note("many: ${bitmaps.size} pages")
        assertTrue("expected several pages, got ${bitmaps.size}", bitmaps.size > 1)
        // The last page must carry more than the summary: rows above the totals means a large
        // share of the upper area is not empty. Count dark-ink pixels in the band under the header.
        val last = bitmaps.last()
        var ink = 0
        for (x in 0 until last.width step 3) for (y in 40 until 330 step 3) {
            val c = last.getPixel(x, y)
            if (Color.red(c) < 90 && Color.green(c) < 90 && Color.blue(c) < 120) ink++
        }
        note("many: last-page ink samples in the table zone = $ink")
        assertTrue("last page has no table rows above the totals", ink > 150)
    }

    @Test
    fun shareIntentCarriesAReadablePdf() {
        val file = render(session, "share")
        val intent = ReceiptPdf.sendIntent(context, file, "application/pdf")
        assertEquals("application/pdf", intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)!!
        val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        assertEquals(file.length(), bytes.size.toLong())
        assertEquals("%PDF-", bytes.copyOf(5).decodeToString())
        val handlers = context.packageManager.queryIntentActivities(intent, 0).size
        note("share: uri=$uri, ${bytes.size} bytes read through the provider, $handlers direct handlers")
    }

    @Test
    fun realShareSheetOpensForThePdf() {
        val file = render(session, "sharesheet")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { ReceiptPdf.sharePdf(it, file) }
            Thread.sleep(4_000)
            val shot = File(out, "share-sheet.png")
            assertTrue("screenshot failed", device.takeScreenshot(shot))
            note("share sheet: screenshot ${shot.length()} bytes")
            device.pressBack()
        }
    }

    private class RecordingAdapter(val inner: PrintDocumentAdapter, val events: MutableList<String>) :
        PrintDocumentAdapter() {
        override fun onStart() { events += "start"; inner.onStart() }
        override fun onLayout(
            oldAttributes: PrintAttributes?, newAttributes: PrintAttributes?,
            cancellationSignal: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?,
        ) { events += "layout"; inner.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras) }
        override fun onWrite(
            pages: Array<PageRange>, destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal?, callback: WriteResultCallback,
        ) { events += "write"; inner.onWrite(pages, destination, cancellationSignal, callback) }
        override fun onFinish() { events += "finish"; inner.onFinish() }
    }

    @Test
    fun realPrintFrameworkDrivesTheAdapter() {
        val file = render(many, "print")
        val events = CopyOnWriteArrayList<String>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val pm = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
                val job = pm.print("إيصال بيع", RecordingAdapter(ReceiptPdf.printAdapter(file, "إيصال بيع"), events), null)
                note("print: job created, id=${job.id}")
            }
            val deadline = System.currentTimeMillis() + 40_000
            while (System.currentTimeMillis() < deadline && !(events.contains("layout") && events.contains("write"))) {
                Thread.sleep(500)
            }
            Thread.sleep(2_000)
            val shot = File(out, "print-preview.png")
            device.takeScreenshot(shot)
            note("print events: $events")
            device.pressBack()
        }
        assertTrue("print framework never laid out the document: $events", events.contains("layout"))
        assertTrue("print framework never asked for the pages: $events", events.contains("write"))
    }
}
