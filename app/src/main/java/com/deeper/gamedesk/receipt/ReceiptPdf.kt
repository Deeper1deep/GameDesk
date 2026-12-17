package com.deeper.gamedesk.receipt

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.core.content.FileProvider
import com.deeper.gamedesk.R
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

/**
 * Renders a receipt to a PDF and hands the receipt files (PDF and CSV) to other apps: share
 * through the receipts FileProvider, or print through [PrintManager]. The PDF is drawn
 * by [InvoicePainter] (right-to-left, paginated when a long receipt runs past one A4 page).
 * No new dependencies: [PdfDocument], [PdfRenderer], [PrintManager], and FileProvider are
 * platform or androidx.core, which the app already uses.
 */
object ReceiptPdf {

    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842

    /**
     * Renders [model] to `cacheDir/receipts/receipt-<kind>-<now>.pdf` and returns the file. The page
     * is the branded invoice: [InvoicePainter] lays [invoiceContent] out (the same structure the
     * on-screen preview shows), with the shop [logo] when there is one.
     */
    fun renderPdf(
        context: Context,
        model: ReceiptModel,
        labels: ReceiptLabels,
        paymentMethodLabel: String?,
        symbol: String,
        logo: Bitmap? = null,
    ): File {
        val content = invoiceContent(model, labels, paymentMethodLabel, symbol)
        val painter = InvoicePainter(InvoiceFonts.load(context), content, logo)
        val document = PdfDocument()
        try {
            val count = painter.pageCount
            for (index in 0 until count) {
                val page = document.startPage(
                    PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, index + 1).create(),
                )
                val pageLabel = if (count > 1) {
                    context.getString(R.string.receipt_page_of, index + 1, count)
                } else {
                    null
                }
                painter.drawPage(page.canvas, index, pageLabel)
                document.finishPage(page)
            }
            val dir = File(context.cacheDir, "receipts").apply { mkdirs() }
            val file = File(
                dir,
                "receipt-${model.kind.name.lowercase(Locale.ROOT)}-${System.currentTimeMillis()}.pdf",
            )
            FileOutputStream(file).use { document.writeTo(it) }
            return file
        } finally {
            document.close()
        }
    }

    /** Writes CSV [text] (already BOM-prefixed by [receiptCsv]) to `cacheDir/exports/`. */
    fun writeCsvFile(context: Context, text: String): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "receipts-${System.currentTimeMillis()}.csv")
        file.writeText(text, Charsets.UTF_8)
        return file
    }

    /** Shares a receipt PDF with any app that takes one, read-only through the receipts provider. */
    fun sharePdf(context: Context, file: File) {
        shareFile(context, file, "application/pdf", context.getString(R.string.receipt_share_pdf))
    }

    /** Shares a receipt CSV export, read-only through the receipts provider. */
    fun shareCsv(context: Context, file: File) {
        shareFile(context, file, "text/csv", context.getString(R.string.receipt_export_csv))
    }

    private fun shareFile(context: Context, file: File, mimeType: String, chooserTitle: String) {
        context.startActivity(Intent.createChooser(sendIntent(context, file, mimeType), chooserTitle))
    }

    /** The ACTION_SEND intent for [file], read-only through the receipts FileProvider. */
    fun sendIntent(context: Context, file: File, mimeType: String): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.receipts", file)
        return Intent(Intent.ACTION_SEND)
            .setType(mimeType)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /**
     * Prints a receipt PDF file, asking for A4 portrait with no extra margins (the invoice is laid
     * out on A4). The print framework treats these attributes as the default only: the user or the
     * printer service may still pick another supported size, and [printAdapter] handles that.
     * The page count comes from [PdfRenderer]; a file that cannot be read reports one page rather
     * than failing the job.
     */
    fun printPdf(context: Context, file: File, jobName: String) {
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val attributes = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        printManager.print(jobName, printAdapter(file, jobName), attributes)
    }

    /**
     * The adapter that hands [file] to the print framework, honouring the page ranges the framework
     * asks for. When every page is wanted and the target paper is the PDF's own size (A4), the
     * file's bytes are copied untouched (vector text, nothing re-encoded). Otherwise — a page
     * selection, or a printer that reports a different paper size — only the requested pages are
     * written, each rendered onto a page of the target size. A selection is never ignored: asking
     * for page 2 of 3 prints page 2 only.
     */
    fun printAdapter(file: File, jobName: String): PrintDocumentAdapter {
        return object : PrintDocumentAdapter() {
            /** Paper the framework last laid the job out for; null until [onLayout] runs. */
            private var media: PrintAttributes.MediaSize? = null

            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes?,
                cancellationSignal: android.os.CancellationSignal?,
                callback: LayoutResultCallback,
                extras: android.os.Bundle?,
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                media = newAttributes?.mediaSize
                val pages = PrintPages.countPages(file)
                val info = PrintDocumentInfo.Builder(jobName)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(pages)
                    .build()
                callback.onLayoutFinished(info, newAttributes != oldAttributes)
            }

            override fun onWrite(
                pages: Array<PageRange>,
                destination: ParcelFileDescriptor,
                cancellationSignal: android.os.CancellationSignal?,
                callback: WriteResultCallback,
            ) {
                try {
                    val total = PrintPages.countPages(file, fallback = 0)
                    val wanted = PrintPages.selectedIndexes(pages, total)
                    val target = PrintPages.targetSizePoints(media)
                    val copyWhole = total == 0 ||
                        (wanted.size == total && PrintPages.isSourceSize(target))
                    if (copyWhole) {
                        FileInputStream(file).use { input ->
                            FileOutputStream(destination.fileDescriptor).use { output ->
                                input.copyTo(output)
                            }
                        }
                        callback.onWriteFinished(pages)
                        return
                    }
                    if (wanted.isEmpty()) {
                        callback.onWriteFailed("no valid pages requested")
                        return
                    }
                    val written = PrintPages.writeSelected(
                        file, wanted, target, destination, cancellationSignal,
                    )
                    if (written) callback.onWriteFinished(pages) else callback.onWriteCancelled()
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                }
            }
        }
    }
}

/**
 * Page selection and re-paging for [ReceiptPdf.printAdapter], kept apart so the selection rules are
 * plain functions that unit tests can call.
 */
internal object PrintPages {
    private const val SOURCE_WIDTH = 595
    private const val SOURCE_HEIGHT = 842

    /** Render scale for re-paged output: about 216 dpi, sharp for text, one page in memory at a time. */
    private const val RENDER_SCALE = 3

    /** Pages in [file], or [fallback] when it cannot be opened as a PDF. */
    fun countPages(file: File, fallback: Int = 1): Int = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { it.pageCount }
        }
    } catch (e: Exception) {
        fallback
    }

    /**
     * The zero-based page indexes the framework asked for, ascending, without duplicates, clamped
     * to `0 until pageCount`. [PageRange.ALL_PAGES] means everything; ranges are inclusive, may
     * overlap, may arrive in any order and may run past the end (the part beyond the document is
     * dropped). Reversed or empty input yields no pages rather than an exception.
     */
    fun selectedIndexes(ranges: Array<PageRange>, pageCount: Int): List<Int> {
        if (pageCount <= 0) return emptyList()
        val selected = sortedSetOf<Int>()
        for (range in ranges) {
            val from = maxOf(range.start, 0)
            val to = minOf(range.end, pageCount - 1)
            if (from > to) continue
            for (index in from..to) selected += index
        }
        return selected.toList()
    }

    /** The paper to write pages for, in PDF points (1/72 inch); A4 when the framework gave none. */
    fun targetSizePoints(media: PrintAttributes.MediaSize?): Pair<Int, Int> {
        if (media == null) return SOURCE_WIDTH to SOURCE_HEIGHT
        // MediaSize is in mils (1/1000 inch): 72 points per 1000 mils is 0.072.
        val width = Math.round(media.widthMils * 72f / 1000f)
        val height = Math.round(media.heightMils * 72f / 1000f)
        if (width <= 0 || height <= 0) return SOURCE_WIDTH to SOURCE_HEIGHT
        return width to height
    }

    /** True when [size] is A4 portrait within a point, i.e. the PDF already fits the paper. */
    fun isSourceSize(size: Pair<Int, Int>): Boolean =
        Math.abs(size.first - SOURCE_WIDTH) <= 1 && Math.abs(size.second - SOURCE_HEIGHT) <= 1

    /**
     * Writes only [indexes] of [file] to [destination], each page drawn centred and scaled to fit a
     * [target]-sized page. Returns false when [signal] cancelled the job part-way.
     */
    fun writeSelected(
        file: File,
        indexes: List<Int>,
        target: Pair<Int, Int>,
        destination: ParcelFileDescriptor,
        signal: android.os.CancellationSignal?,
    ): Boolean {
        val document = PdfDocument()
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    for ((outputIndex, pageIndex) in indexes.withIndex()) {
                        if (signal?.isCanceled == true) return false
                        renderer.openPage(pageIndex).use { source ->
                            val bitmap = Bitmap.createBitmap(
                                source.width * RENDER_SCALE,
                                source.height * RENDER_SCALE,
                                Bitmap.Config.ARGB_8888,
                            )
                            try {
                                bitmap.eraseColor(android.graphics.Color.WHITE)
                                source.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                val page = document.startPage(
                                    PdfDocument.PageInfo.Builder(target.first, target.second, outputIndex + 1)
                                        .create(),
                                )
                                val fit = minOf(
                                    target.first.toFloat() / bitmap.width,
                                    target.second.toFloat() / bitmap.height,
                                )
                                val drawnWidth = bitmap.width * fit
                                val drawnHeight = bitmap.height * fit
                                val matrix = android.graphics.Matrix().apply {
                                    postScale(fit, fit)
                                    postTranslate(
                                        (target.first - drawnWidth) / 2f,
                                        (target.second - drawnHeight) / 2f,
                                    )
                                }
                                page.canvas.drawBitmap(bitmap, matrix, null)
                                document.finishPage(page)
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                }
            }
            FileOutputStream(destination.fileDescriptor).use { document.writeTo(it) }
            return true
        } finally {
            document.close()
        }
    }
}
