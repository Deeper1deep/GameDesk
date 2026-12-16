package com.deeper.gamedesk.receipt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.deeper.gamedesk.R

/** The brand typefaces (IBM Plex Sans Arabic) used by the PDF, real weights, no synthetic bold. */
class InvoiceFonts(
    val regular: Typeface,
    val medium: Typeface,
    val semibold: Typeface,
    val bold: Typeface,
) {
    companion object {
        fun load(context: Context): InvoiceFonts {
            fun font(id: Int): Typeface = try {
                ResourcesCompat.getFont(context, id)
            } catch (_: Exception) {
                null
            } ?: Typeface.DEFAULT
            return InvoiceFonts(
                regular = font(R.font.plex_arabic_regular),
                medium = font(R.font.plex_arabic_medium),
                semibold = font(R.font.plex_arabic_semibold),
                bold = font(R.font.plex_arabic_bold),
            )
        }
    }
}

/**
 * Lays an [InvoiceContent] out on A4 pages and draws any page of it onto a [Canvas]. The PDF
 * writer feeds it a PDF page canvas; tests feed it a bitmap canvas, so the screenshot is the
 * very drawing code the PDF uses. All measures are PDF points (1/72 in).
 *
 * Text goes through [StaticLayout] with a right-to-left base direction: Arabic is shaped and
 * joined by the platform, long text wraps (a single over-long word breaks by character rather
 * than running off the page), and Latin or digit runs (station names, "#12", times, amounts)
 * keep their own left-to-right order inside the Arabic line. An item table that does not fit on
 * one page continues on the next with its header repeated; the summary block is never split.
 */
class InvoicePainter(
    private val fonts: InvoiceFonts,
    private val content: InvoiceContent,
    private val logo: Bitmap? = null,
) {
    private class Page(val draws: MutableList<(Canvas) -> Unit> = mutableListOf())

    private val pages = mutableListOf<Page>()
    private var page = Page()
    private var y = 0f

    private val rowCounts = mutableListOf<Int>()

    val pageCount: Int get() = pages.size

    /** How many item rows each page carries, in page order (for tests of the pagination). */
    val rowsPerPage: List<Int> get() = rowCounts.toList()

    init {
        layout()
    }

    // ---- primitives ------------------------------------------------------------------------

    private fun paint(typeface: Typeface, size: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = size
        this.color = color
    }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    private fun stroke(color: Int, width: Float = 0.8f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width
    }

    private fun text(
        value: String,
        paint: TextPaint,
        width: Float,
        opposite: Boolean = false,
        center: Boolean = false,
    ): StaticLayout {
        val alignment = when {
            center -> Layout.Alignment.ALIGN_CENTER
            opposite -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        return StaticLayout.Builder.obtain(value, 0, value.length, paint, width.toInt().coerceAtLeast(1))
            .setAlignment(alignment)
            .setTextDirection(TextDirectionHeuristics.RTL)
            .setLineSpacing(0f, 1.18f)
            .setIncludePad(false)
            .build()
    }

    private fun draw(block: (Canvas) -> Unit) {
        page.draws += block
    }

    private fun drawText(layout: StaticLayout, x: Float, top: Float) = draw { c ->
        c.save()
        c.translate(x, top)
        layout.draw(c)
        c.restore()
    }

    private fun newPage() {
        page = Page()
        pages += page
        rowCounts += 0
        y = MARGIN_TOP
        draw { c -> c.drawRect(0f, 0f, PAGE_W, 7f, fill(InvoicePalette.PURPLE)) }
    }

    private fun ensure(height: Float, continuation: () -> Unit = {}) {
        if (y + height > PAGE_H - FOOTER_H) {
            newPage()
            continuation()
        }
    }

    // ---- layout ----------------------------------------------------------------------------

    private fun layout() {
        newPage()
        header()
        metaCard()
        tableHeader()
        val measured = content.rows.map { measureRow(it) }
        val summaryHeight = measureSummary().height
        content.rows.forEachIndexed { i, row ->
            // Keep the last rows together with the totals: if the totals will not fit under the
            // last rows, move those rows to the next page with them rather than leaving the
            // totals alone on a page of their own.
            if (i == (content.rows.size - KEEP_WITH_TOTALS).coerceAtLeast(0) && content.rows.size > KEEP_WITH_TOTALS) {
                val tail = measured.drop(i).sumOf { it.height.toDouble() }.toFloat()
                ensure(tail + 14f + summaryHeight) {
                    continuationHeader()
                    tableHeader()
                }
            }
            itemRow(row)
        }
        y += 14f
        summary()
    }

    private fun header() {
        val titlePaint = paint(fonts.semibold, 11f, InvoicePalette.PURPLE_DEEP)
        val measured = text(content.title, titlePaint, 200f)
        val textW = kotlin.math.ceil(measured.getLineWidth(0).coerceAtMost(200f)) + 2f
        val titleLayout = text(content.title, titlePaint, textW)
        val pillW = textW + 28f
        val pillH = titleLayout.height + 12f
        val logoSize = if (logo != null) LOGO else 0f
        val logoGap = if (logo != null) 12f else 0f
        val nameW = CONTENT_W - logoSize - logoGap - pillW - 16f
        val name = content.shopName.takeIf { it.isNotBlank() }
            ?.let { text(it, paint(fonts.bold, 19f, InvoicePalette.INK), nameW) }
        val blockH = maxOf(logoSize, name?.height?.toFloat() ?: 0f, pillH)
        val top = y

        if (logo != null) {
            val box = RectF(RIGHT - LOGO, top, RIGHT, top + LOGO)
            val bmp = logo
            draw { c ->
                val path = Path().apply { addRoundRect(box, 12f, 12f, Path.Direction.CW) }
                c.drawRoundRect(box, 12f, 12f, fill(InvoicePalette.PAPER))
                c.save()
                c.clipPath(path)
                val scale = minOf((LOGO - 8f) / bmp.width, (LOGO - 8f) / bmp.height)
                val w = bmp.width * scale
                val h = bmp.height * scale
                val dst = RectF(
                    box.centerX() - w / 2, box.centerY() - h / 2,
                    box.centerX() + w / 2, box.centerY() + h / 2,
                )
                c.drawBitmap(bmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
                c.restore()
                c.drawRoundRect(box, 12f, 12f, stroke(InvoicePalette.PURPLE_LINE))
            }
        }
        if (name != null) {
            drawText(name, LEFT + pillW + 16f, top + (blockH - name.height) / 2)
        }
        val pill = RectF(LEFT, top + (blockH - pillH) / 2, LEFT + pillW, top + (blockH + pillH) / 2)
        draw { c -> c.drawRoundRect(pill, pillH / 2, pillH / 2, fill(InvoicePalette.PURPLE_TINT)) }
        drawText(titleLayout, pill.left + 14f, pill.top + 6f)

        y = top + blockH + 18f
        val ruleY = y
        draw { c -> c.drawRect(LEFT, ruleY, RIGHT, ruleY + 1.2f, fill(InvoicePalette.PURPLE_LINE)) }
        y += 16f
    }

    private fun metaCard() {
        val fields = content.meta.filter { it.value.isNotBlank() } + listOfNotNull(content.customer)
        if (fields.isEmpty()) return
        val colW = (CONTENT_W - 2 * 14f) / fields.size
        val labelPaint = paint(fonts.regular, 9.5f, InvoicePalette.MUTED)
        val valuePaint = paint(fonts.semibold, 12f, InvoicePalette.INK)
        val cells = fields.map { f ->
            val label = f.label.takeIf { it.isNotBlank() }?.let { text(it, labelPaint, colW - 12f) }
            label to text(f.value, valuePaint, colW - 12f)
        }
        val cellH = cells.maxOf { (l, v) -> (l?.height ?: 0) + 3 + v.height }.toFloat()
        val cardH = cellH + 24f
        ensure(cardH)
        val top = y
        val card = RectF(LEFT, top, RIGHT, top + cardH)
        draw { c ->
            c.drawRoundRect(card, 10f, 10f, fill(InvoicePalette.PURPLE_WASH))
            c.drawRoundRect(card, 10f, 10f, stroke(InvoicePalette.PURPLE_LINE))
        }
        cells.forEachIndexed { i, (label, value) ->
            val x = RIGHT - 14f - (i + 1) * colW + 6f
            var cy = top + 12f
            if (label != null) {
                drawText(label, x, cy)
                cy += label.height + 3f
            }
            drawText(value, x, cy)
        }
        y = top + cardH + 20f
    }

    private fun tableHeader() {
        val p = paint(fonts.semibold, 10f, InvoicePalette.PURPLE_DEEP)
        val h = 28f
        val top = y
        val bar = RectF(LEFT, top, RIGHT, top + h)
        draw { c -> c.drawRoundRect(bar, 8f, 8f, fill(InvoicePalette.PURPLE_TINT)) }
        val item = text(content.itemHeader, p, ITEM_W)
        val qty = text(content.quantityHeader, p, QTY_W, center = true)
        val amt = text(content.amountHeader, p, AMOUNT_W, opposite = true)
        val ty = top + (h - item.height) / 2
        if (content.itemHeader.isNotBlank()) drawText(item, RIGHT - CELL_PAD - ITEM_W, ty)
        if (content.quantityHeader.isNotBlank()) drawText(qty, qtyX(), ty)
        if (content.amountHeader.isNotBlank()) drawText(amt, LEFT + CELL_PAD, ty)
        y = top + h
    }

    private fun qtyX() = LEFT + CELL_PAD + AMOUNT_W
    private fun itemX() = RIGHT - CELL_PAD - ITEM_W

    private class RowLayout(val label: StaticLayout, val qty: StaticLayout, val amount: StaticLayout) {
        val height: Float get() = maxOf(label.height, qty.height, amount.height) + 2 * ROW_PAD
    }

    private fun measureRow(row: InvoiceRow): RowLayout {
        val body = paint(fonts.regular, 11.5f, InvoicePalette.INK)
        val strong = paint(fonts.medium, 11.5f, InvoicePalette.INK)
        return RowLayout(
            label = text(row.label, body, ITEM_W),
            qty = text(row.quantity.toString(), body, QTY_W, center = true),
            amount = text(row.amount, strong, AMOUNT_W, opposite = true),
        )
    }

    private fun itemRow(row: InvoiceRow) {
        val m = measureRow(row)
        val label = m.label
        val qty = m.qty
        val amount = m.amount
        val rowH = m.height
        ensure(rowH) {
            continuationHeader()
            tableHeader()
        }
        rowCounts[rowCounts.lastIndex] = rowCounts.last() + 1
        val top = y
        val textTop = top + ROW_PAD
        drawText(label, itemX(), textTop)
        drawText(qty, qtyX(), textTop)
        drawText(amount, LEFT + CELL_PAD, textTop)
        val line = top + rowH
        draw { c -> c.drawRect(LEFT, line - 0.6f, RIGHT, line, fill(InvoicePalette.HAIRLINE)) }
        y = line
    }

    private fun continuationHeader() {
        val name = text(content.shopName, paint(fonts.semibold, 11f, InvoicePalette.INK), CONTENT_W * 0.6f)
        val title = text(content.title, paint(fonts.regular, 10f, InvoicePalette.MUTED), CONTENT_W * 0.3f, opposite = true)
        val h = maxOf(name.height, title.height).toFloat()
        drawText(name, RIGHT - CONTENT_W * 0.6f, y)
        drawText(title, LEFT, y + (h - title.height) / 2)
        y += h + 10f
        val ruleY = y
        draw { c -> c.drawRect(LEFT, ruleY, RIGHT, ruleY + 1f, fill(InvoicePalette.PURPLE_LINE)) }
        y += 14f
    }

    private class SummaryLayout(
        val boxW: Float,
        val rows: List<Pair<StaticLayout, StaticLayout>>,
        val rowHeights: List<Float>,
        val totalLabel: StaticLayout,
        val totalValue: StaticLayout,
        val totalH: Float,
        val leftH: Float,
        val detailW: Float,
        val details: List<Pair<StaticLayout, StaticLayout>>,
        val detailHeights: List<Float>,
        val detailsH: Float,
    ) {
        val height: Float get() = maxOf(leftH, detailsH)
    }

    private fun measureSummary(): SummaryLayout {
        val boxW = 252f
        val label = paint(fonts.regular, 11f, InvoicePalette.MUTED)
        val value = paint(fonts.medium, 11.5f, InvoicePalette.INK)
        val rows = content.summary.map { f ->
            text(f.label, label, boxW * 0.5f) to text(f.value, value, boxW * 0.5f - 4f, opposite = true)
        }
        val rowHeights = rows.map { (l, v) -> maxOf(l.height, v.height) + 10f }
        val totalLabel = text(content.total.label, paint(fonts.semibold, 12f, InvoicePalette.PAPER), boxW * 0.4f)
        val totalValue = text(content.total.value, paint(fonts.bold, 15f, InvoicePalette.PAPER), boxW * 0.6f - 28f, opposite = true)
        val totalH = maxOf(totalLabel.height, totalValue.height) + 24f
        val leftH = rowHeights.sum() + 8f + totalH

        val dLabel = paint(fonts.regular, 9.5f, InvoicePalette.MUTED)
        val dValue = paint(fonts.semibold, 11.5f, InvoicePalette.INK)
        val detailW = CONTENT_W - boxW - 20f
        val details = content.details.map { f -> text(f.label, dLabel, detailW - 24f) to text(f.value, dValue, detailW - 24f) }
        val detailHeights = details.map { (l, v) -> l.height + 3f + v.height + 20f }
        val detailsH = detailHeights.sum() + if (details.size > 1) (details.size - 1) * 8f else 0f
        return SummaryLayout(boxW, rows, rowHeights, totalLabel, totalValue, totalH, leftH, detailW, details, detailHeights, detailsH)
    }

    private fun summary() {
        val m = measureSummary()
        val boxW = m.boxW
        val rows = m.rows
        val rowHeights = m.rowHeights
        val totalLabel = m.totalLabel
        val totalValue = m.totalValue
        val totalH = m.totalH
        val leftH = m.leftH
        val detailW = m.detailW
        val details = m.details
        val detailHeights = m.detailHeights
        val detailsH = m.detailsH
        ensure(maxOf(leftH, detailsH))
        val top = y
        var cy = top
        rows.forEachIndexed { i, (l, v) ->
            val h = rowHeights[i]
            drawText(l, LEFT + boxW * 0.5f, cy + 5f)
            drawText(v, LEFT, cy + 5f)
            cy += h
        }
        cy += 8f
        val totalBox = RectF(LEFT, cy, LEFT + boxW, cy + totalH)
        draw { c -> c.drawRoundRect(totalBox, 12f, 12f, fill(InvoicePalette.PURPLE)) }
        drawText(totalLabel, LEFT + boxW - 14f - boxW * 0.4f, cy + (totalH - totalLabel.height) / 2)
        drawText(totalValue, LEFT + 14f, cy + (totalH - totalValue.height) / 2)

        var dy = top
        details.forEachIndexed { i, (l, v) ->
            val h = detailHeights[i]
            val card = RectF(RIGHT - detailW, dy, RIGHT, dy + h)
            draw { c ->
                c.drawRoundRect(card, 10f, 10f, fill(InvoicePalette.PURPLE_WASH))
                c.drawRoundRect(card, 10f, 10f, stroke(InvoicePalette.PURPLE_LINE))
            }
            drawText(l, RIGHT - 12f - (detailW - 24f), dy + 10f)
            drawText(v, RIGHT - 12f - (detailW - 24f), dy + 10f + l.height + 3f)
            dy += h + 8f
        }
        y = top + maxOf(leftH, detailsH)
    }

    // ---- drawing ---------------------------------------------------------------------------

    /** Draws page [index] (0-based), including its footer, onto [canvas]. */
    fun drawPage(canvas: Canvas, index: Int, pageLabel: String? = null) {
        canvas.drawColor(InvoicePalette.PAPER)
        pages[index].draws.forEach { it(canvas) }
        val ruleY = PAGE_H - FOOTER_H + 8f
        canvas.drawRect(LEFT, ruleY, RIGHT, ruleY + 0.8f, fill(InvoicePalette.HAIRLINE))
        // The brand name is Latin: it sits on the logical end (left); the thanks line is centred.
        canvas.save()
        canvas.translate(LEFT, ruleY + 12f)
        text("GameDesk", paint(fonts.semibold, 9.5f, InvoicePalette.PURPLE), 120f, opposite = true)
            .also { it.draw(canvas) }
        canvas.restore()
        if (index == pages.lastIndex && content.thanks.isNotBlank()) {
            canvas.save()
            canvas.translate(RIGHT - CONTENT_W, ruleY + 12f)
            text(content.thanks, paint(fonts.medium, 10.5f, InvoicePalette.PURPLE_DEEP), CONTENT_W, center = true).draw(canvas)
            canvas.restore()
        }
        if (pageLabel != null) {
            canvas.save()
            canvas.translate(RIGHT - 140f, ruleY + 12f)
            text(pageLabel, paint(fonts.regular, 9.5f, InvoicePalette.MUTED), 140f).draw(canvas)
            canvas.restore()
        }
    }

    companion object {
        const val PAGE_W = 595f
        const val PAGE_H = 842f
        private const val MARGIN = 40f
        private const val MARGIN_TOP = 34f
        private const val FOOTER_H = 52f
        private const val LEFT = MARGIN
        private const val RIGHT = PAGE_W - MARGIN
        private const val CONTENT_W = PAGE_W - 2 * MARGIN
        private const val LOGO = 54f
        private const val CELL_PAD = 12f
        private const val ROW_PAD = 9f
        private const val KEEP_WITH_TOTALS = 2

        // Table columns. Constants (not instance properties): layout() runs from init, before any
        // property declared in the class body would be initialised.
        private const val QTY_W = 64f
        private const val AMOUNT_W = 112f
        private const val ITEM_W = CONTENT_W - QTY_W - AMOUNT_W - 2 * CELL_PAD
    }
}
