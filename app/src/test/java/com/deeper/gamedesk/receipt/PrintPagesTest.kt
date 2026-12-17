package com.deeper.gamedesk.receipt

import android.print.PageRange
import android.print.PrintAttributes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the receipt print adapter's page selection: it used to copy the whole PDF
 * whatever pages the print dialog asked for. These cover single-page, selected-page, multi-range
 * and full-document requests plus the safety edges (out of range, overlap, empty, odd order).
 */
@RunWith(RobolectricTestRunner::class)
class PrintPagesTest {

    private fun pick(count: Int, vararg ranges: PageRange) =
        PrintPages.selectedIndexes(arrayOf(*ranges), count)

    @Test
    fun singlePageDocumentPrintsThatPage() {
        assertEquals(listOf(0), pick(1, PageRange.ALL_PAGES))
        assertEquals(listOf(0), pick(1, PageRange(0, 0)))
    }

    @Test
    fun selectingOnePageOfManyReturnsOnlyThatPage() {
        assertEquals(listOf(1), pick(3, PageRange(1, 1)))
        assertEquals(listOf(2), pick(3, PageRange(2, 2)))
    }

    @Test
    fun multipleRangesAreCombined() {
        assertEquals(listOf(0, 2, 3), pick(5, PageRange(0, 0), PageRange(2, 3)))
    }

    @Test
    fun overlappingAndUnorderedRangesAreSortedWithoutDuplicates() {
        assertEquals(listOf(0, 1, 2, 4), pick(5, PageRange(4, 4), PageRange(1, 2), PageRange(0, 1)))
    }

    @Test
    fun allPagesAndFullRangeSelectTheWholeDocument() {
        assertEquals(listOf(0, 1, 2, 3), pick(4, PageRange.ALL_PAGES))
        assertEquals(listOf(0, 1, 2, 3), pick(4, PageRange(0, 3)))
    }

    @Test
    fun rangesPastTheEndAreClampedAndFullyOutOfRangeAreDropped() {
        assertEquals(listOf(2), pick(3, PageRange(2, 40)))
        assertEquals(emptyList<Int>(), pick(3, PageRange(7, 9)))
    }

    @Test
    fun emptyInputOrEmptyDocumentSelectsNothing() {
        assertEquals(emptyList<Int>(), PrintPages.selectedIndexes(emptyArray(), 3))
        assertEquals(emptyList<Int>(), pick(0, PageRange.ALL_PAGES))
    }

    @Test
    fun noMediaSizeMeansA4() {
        assertEquals(595 to 842, PrintPages.targetSizePoints(null))
        assertTrue(PrintPages.isSourceSize(PrintPages.targetSizePoints(PrintAttributes.MediaSize.ISO_A4)))
    }

    @Test
    fun otherPaperSizesAreConvertedFromMilsToPoints() {
        // Letter is 8.5 x 11 inch: 612 x 792 points. It is not the PDF's own size, so pages are re-paged.
        val letter = PrintPages.targetSizePoints(PrintAttributes.MediaSize.NA_LETTER)
        assertEquals(612 to 792, letter)
        assertFalse(PrintPages.isSourceSize(letter))
        // A5 is 148 x 210 mm: about 420 x 595 points.
        val a5 = PrintPages.targetSizePoints(PrintAttributes.MediaSize.ISO_A5)
        assertEquals(420 to 595, a5)
        assertFalse(PrintPages.isSourceSize(a5))
    }
}
