package com.deeper.gamedesk.receipt

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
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
     * Prints a receipt PDF file. The adapter copies the file's own bytes to the printer, so
     * the printed page is the same PDF (vector text, not a bitmap). The page count comes from
     * [PdfRenderer]; a file that cannot be read reports one page rather than failing the job.
     */
    fun printPdf(context: Context, file: File, jobName: String) {
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        printManager.print(jobName, printAdapter(file, jobName), null)
    }

    /** The adapter that hands [file]'s own bytes to the print framework. */
    fun printAdapter(file: File, jobName: String): PrintDocumentAdapter {
        return object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: android.print.PrintAttributes?,
                newAttributes: android.print.PrintAttributes?,
                cancellationSignal: android.os.CancellationSignal?,
                callback: LayoutResultCallback,
                extras: android.os.Bundle?,
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                val pages = try {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).let { pfd ->
                        PdfRenderer(pfd).use { renderer -> renderer.pageCount }
                    }
                } catch (e: Exception) {
                    1
                }
                val info = PrintDocumentInfo.Builder(jobName)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(pages)
                    .build()
                callback.onLayoutFinished(info, newAttributes != oldAttributes)
            }

            override fun onWrite(
                pages: Array<android.print.PageRange>,
                destination: ParcelFileDescriptor,
                cancellationSignal: android.os.CancellationSignal?,
                callback: WriteResultCallback,
            ) {
                try {
                    FileInputStream(file).use { input ->
                        FileOutputStream(destination.fileDescriptor).use { output ->
                            input.copyTo(output)
                        }
                    }
                    callback.onWriteFinished(pages)
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                }
            }
        }
    }
}
