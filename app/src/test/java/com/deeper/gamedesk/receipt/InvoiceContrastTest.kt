package com.deeper.gamedesk.receipt

import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG contrast of every text/background pair the invoice draws: all must reach 4.5:1. */
class InvoiceContrastTest {

    private fun lum(c: Int): Double {
        fun ch(v: Int): Double {
            val x = v / 255.0
            return if (x <= 0.03928) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch((c shr 16) and 0xFF) + 0.7152 * ch((c shr 8) and 0xFF) + 0.0722 * ch(c and 0xFF)
    }

    private fun ratio(a: Int, b: Int): Double {
        val l1 = lum(a)
        val l2 = lum(b)
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    private fun check(name: String, fg: Int, bg: Int) {
        val r = ratio(fg, bg)
        assertTrue("$name contrast is %.2f:1, needs 4.5:1".format(r), r >= 4.5)
    }

    @Test
    fun allInvoiceTextPairsReadWell() {
        check("body ink on paper", InvoicePalette.INK, InvoicePalette.PAPER)
        check("muted label on paper", InvoicePalette.MUTED, InvoicePalette.PAPER)
        check("muted label on meta card", InvoicePalette.MUTED, InvoicePalette.PURPLE_WASH)
        check("ink on meta card", InvoicePalette.INK, InvoicePalette.PURPLE_WASH)
        check("deep purple on title pill and table header", InvoicePalette.PURPLE_DEEP, InvoicePalette.PURPLE_TINT)
        check("deep purple thanks line on paper", InvoicePalette.PURPLE_DEEP, InvoicePalette.PAPER)
        check("brand purple wordmark on paper", InvoicePalette.PURPLE, InvoicePalette.PAPER)
        check("white total on purple", InvoicePalette.PAPER, InvoicePalette.PURPLE)
    }
}
