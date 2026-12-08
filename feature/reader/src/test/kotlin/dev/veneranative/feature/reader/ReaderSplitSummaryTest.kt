package dev.veneranative.feature.reader

import dev.veneranative.core.model.ComicPage
import dev.veneranative.core.model.PageSizeState
import dev.veneranative.core.model.PageCrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderSplitSummaryTest {

    private fun wide(index: Int) = ComicPage(index, "wide-$index", 2000, 1400)
    private fun portrait(index: Int) = ComicPage(index, "portrait-$index", 1000, 1400)

    /** The two display pages that [PageSplit] produces for one wide source page. */
    private fun halvesOf(source: ComicPage, rightToLeft: Boolean = false) =
        dev.veneranative.core.model.PageSplit.halves(source.widthPx, source.heightPx, rightToLeft = rightToLeft).map { half ->
            source.copy(
                widthPx = half.widthPx,
                crop = PageCrop(source.widthPx, source.heightPx, half.leftPx, 0, half.widthPx, source.heightPx),
            )
        }

    @Test
    fun `count is the number of source pages shown as two halves`() {
        val pages = halvesOf(wide(0)) + portrait(1) + halvesOf(wide(2))
        assertEquals(2, countSplitSourcePages(pages))
    }

    @Test
    fun `an excluded or unresolved page is not counted`() {
        // An excluded double page is on screen as one whole page with no crop.
        assertEquals(0, countSplitSourcePages(listOf(wide(0), portrait(1))))
        // A page whose dimensions were never read keeps its square placeholder and stays whole.
        val unresolved = ComicPage(2, "pending", 1000, 1000, sizeState = PageSizeState.Pending)
        assertEquals(0, countSplitSourcePages(listOf(unresolved)))
        assertEquals(0, countSplitSourcePages(emptyList()))
    }

    @Test
    fun `outcome reports each stage of switching split on`() {
        assertNull(splitOutcome(splitEnabled = false, resolving = true, resolveFailed = false, splitPageCount = 3))
        assertEquals(
            SplitOutcome.Resolving,
            splitOutcome(splitEnabled = true, resolving = true, resolveFailed = false, splitPageCount = 0),
        )
        assertEquals(
            SplitOutcome.Failed,
            splitOutcome(splitEnabled = true, resolving = false, resolveFailed = true, splitPageCount = 0),
        )
        assertEquals(
            SplitOutcome.Applied,
            splitOutcome(splitEnabled = true, resolving = false, resolveFailed = false, splitPageCount = 1),
        )
        assertEquals(
            SplitOutcome.NoDoublePages,
            splitOutcome(splitEnabled = true, resolving = false, resolveFailed = false, splitPageCount = 0),
        )
    }

    @Test
    fun `verdict tells a split page from an excluded and a plain one`() {
        assertEquals(SplitPageVerdict.Split, splitPageVerdict(wide(0), splitEnabled = true, excluded = false))
        assertEquals(SplitPageVerdict.Excluded, splitPageVerdict(wide(0), splitEnabled = true, excluded = true))
        // The chapter switch being off makes every double page an excluded one.
        assertEquals(SplitPageVerdict.Excluded, splitPageVerdict(wide(0), splitEnabled = false, excluded = false))
        assertEquals(SplitPageVerdict.NotDoublePage, splitPageVerdict(portrait(1), splitEnabled = true, excluded = false))
        assertEquals(
            SplitPageVerdict.Unknown,
            splitPageVerdict(ComicPage(2, "p", 1000, 1000, sizeState = PageSizeState.Pending), splitEnabled = true, excluded = false),
        )
    }

    @Test
    fun `preview shows both halves in reading order for a split or excluded double page`() {
        val page = wide(0)
        val leftFirst = splitPreviewSlots(page, SplitPageVerdict.Split, 0.05f, rightToLeft = false)
        assertEquals(listOf(0 to 1100, 900 to 1100), leftFirst.map { it.leftPx to it.widthPx })
        assertEquals(listOf(0, 1), leftFirst.map { it.order })

        val rightFirst = splitPreviewSlots(page, SplitPageVerdict.Excluded, 0.05f, rightToLeft = true)
        assertEquals(listOf(900 to 1100, 0 to 1100), rightFirst.map { it.leftPx to it.widthPx })
    }

    @Test
    fun `preview shows the whole page when there is nothing to split`() {
        val page = portrait(1)
        assertEquals(listOf(SplitPreviewSlot(0, 1000, 0)), splitPreviewSlots(page, SplitPageVerdict.NotDoublePage, 0.05f, false))
        assertEquals(listOf(SplitPreviewSlot(0, 1000, 0)), splitPreviewSlots(page, SplitPageVerdict.Unknown, 0.05f, false))
    }

    @Test
    fun `preview width is capped and never zero`() {
        assertEquals(480, splitPreviewTargetWidthPx(slotWidthPx = 2000, maxWidthPx = 480))
        assertEquals(300, splitPreviewTargetWidthPx(slotWidthPx = 300, maxWidthPx = 480))
        assertEquals(1, splitPreviewTargetWidthPx(slotWidthPx = 0, maxWidthPx = 480))
        assertEquals(1, splitPreviewTargetWidthPx(slotWidthPx = 900, maxWidthPx = 0))
    }
}
