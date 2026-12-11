package com.deeper.gamedesk.receipt

import android.content.Context
import android.content.Intent
import android.graphics.Paint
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
 * right-aligned, one text line per row, paginated when a long receipt runs past one A4 page.
 * No new dependencies: [PdfDocument], [PdfRenderer], [PrintManager], and FileProvider are
 * platform or androidx.core, which the app already uses.
 */
object ReceiptPdf {

    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 36f
    private const val LINE_HEIGHT = 22f

    /** Renders [model] to `cacheDir/receipts/receipt-<kind>-<now>.pdf` and returns the file. */
    fun renderPdf(
        context: Context,
        model: ReceiptModel,
        labels: ReceiptLabels,
        paymentMethodLabel: String?,
        symbol: String,
    ): File {
        val lines = receiptText(model, labels, paymentMethodLabel, symbol)
        val titlePaint = Paint().apply {
            textSize = 18f
            isFakeBoldText = true
            textAlign = Paint.Align.RIGHT
        }
        val totalPaint = Paint().apply {
            textSize = 13f
            isFakeBoldText = true
            textAlign = Paint.Align.RIGHT
        }
        val linePaint = Paint().apply {
            textSize = 12f
            textAlign = Paint.Align.RIGHT
        }
        val document = PdfDocument()
        try {
            var pageNumber = 1
            var page = document.startPage(
                PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create(),
            )
            var y = MARGIN + LINE_HEIGHT
            lines.forEachIndexed { index, line ->
                if (y + LINE_HEIGHT > PAGE_HEIGHT - MARGIN) {
                    document.finishPage(page)
                    pageNumber++
                    page = document.startPage(
                        PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create(),
                    )
                    y = MARGIN + LINE_HEIGHT
                }
                val paint = when {
                    index == 0 -> titlePaint
                    line.startsWith(labels.total) -> totalPaint
                    else -> linePaint
                }
                if (line.isNotEmpty()) {
                    page.canvas.drawText(line, PAGE_WIDTH - MARGIN, y, paint)
                }
                y += LINE_HEIGHT
            }
            document.finishPage(page)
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
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.receipts", file)
        val intent = Intent(Intent.ACTION_SEND)
            .setType(mimeType)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }

    /**
     * Prints a receipt PDF file. The adapter copies the file's own bytes to the printer, so
     * the printed page is the same PDF (vector text, not a bitmap). The page count comes from
     * [PdfRenderer]; a file that cannot be read reports one page rather than failing the job.
     */
    fun printPdf(context: Context, file: File, jobName: String) {
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val adapter = object : PrintDocumentAdapter() {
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
        printManager.print(jobName, adapter, null)
    }
}
