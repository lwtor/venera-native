package dev.veneranative.feature.reader

import dev.veneranative.core.image.decode.PageImageDecoder
import dev.veneranative.core.image.tiling.DecodeStrategy
import dev.veneranative.core.image.tiling.DecodedPageImage
import dev.veneranative.core.image.tiling.PageDecodeRequest
import dev.veneranative.core.image.tiling.PageRegion
import dev.veneranative.core.image.tiling.PageTile
import dev.veneranative.core.image.tiling.PageViewport
import dev.veneranative.core.model.ComicPage
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Window selection for the U-45 zoom-commit prefetch: the tiles decoded while the double-tap
 * tween runs must be exactly the items the commit will show, plus a viewport-height margin.
 */
class TileItemsInOffsetWindowTest {
    private val viewport = PageViewport(100, 100)

    // Two pages of two tiles each; every item is 608 px tall at 1x (600 tile + 8 spacing).
    private val pages = listOf(
        ComicPage(index = 0, imageRef = "p0", widthPx = 800, heightPx = 1200),
        ComicPage(index = 1, imageRef = "p1", widthPx = 800, heightPx = 1200),
    )
    private val decoder = FakeWindowDecoder { zoom ->
        listOf(
            PageTile(
                region = PageRegion(0, 0, 800, 600),
                displayWidthPx = (800 * zoom).roundToInt(),
                displayHeightPx = (600 * zoom).roundToInt(),
            ),
            PageTile(
                region = PageRegion(0, 600, 800, 600),
                displayWidthPx = (800 * zoom).roundToInt(),
                displayHeightPx = (600 * zoom).roundToInt(),
            ),
        )
    }

    @Test fun `window covers the visible strip plus the viewport-height margins`() {
        val heights = tileItemHeightsPxAt(pages, viewport, 1f, decoder, tilePaddingPx = 8f)
        // Item boundaries at 1x in the padding-less content coordinate (U-47):
        // [0,608) [608,1216) [1216,1824) [1824,2432).
        // Offset 700 with viewport 100 -> window [600, 900] -> items 0 and 1.
        assertEquals(0..1, tileItemsInOffsetWindow(700f, 100f, heights, contentPaddingPx = 8f))
        // Deep in item 3: window [2300, 2600] -> item 3 only (the end clamps to the last item).
        assertEquals(3..3, tileItemsInOffsetWindow(2400f, 100f, heights, contentPaddingPx = 8f))
    }

    @Test fun `window clamps to the strip ends without underflowing or overflowing`() {
        val heights = tileItemHeightsPxAt(pages, viewport, 1f, decoder, tilePaddingPx = 8f)
        // Near the top the window start goes negative; it must not fall below item 0.
        assertEquals(0..0, tileItemsInOffsetWindow(10f, 100f, heights, contentPaddingPx = 8f))
        // Near the end the window end goes past the strip; it must not go past item 3.
        assertEquals(3..3, tileItemsInOffsetWindow(2430f, 100f, heights, contentPaddingPx = 8f))
    }

    @Test fun `an empty list yields an empty window`() {
        assertEquals(
            IntRange.EMPTY,
            tileItemsInOffsetWindow(700f, 100f, emptyList(), contentPaddingPx = 8f),
        )
    }

    @Test fun `a window far beyond the strip length covers everything`() {
        val heights = tileItemHeightsPxAt(pages, viewport, 1f, decoder, tilePaddingPx = 8f)
        // A tall viewport (or huge margin) spans the whole strip.
        assertEquals(0..3, tileItemsInOffsetWindow(1300f, 5000f, heights, contentPaddingPx = 8f))
    }

    @Test fun `the selection logic is scale independent - the anchor item stays the same`() {
        val heightsAt1 = tileItemHeightsPxAt(pages, viewport, 1f, decoder, tilePaddingPx = 8f)
        val heightsAt2 = tileItemHeightsPxAt(pages, viewport, 2f, decoder, tilePaddingPx = 8f)
        // The zoom commit doubles the absolute offset (base content point 700 -> layout 1400 at 2x);
        // the pure function only consumes heights, so the anchored item must be the same one at both
        // scales and each scale's window must contain its anchor.
        val anchorAt1 = tileItemIndexAtOffset(700f, heightsAt1, contentPaddingPx = 8f)
        val anchorAt2 = tileItemIndexAtOffset(1400f, heightsAt2, contentPaddingPx = 8f)
        assertEquals(anchorAt1, anchorAt2)
        val windowAt1 = tileItemsInOffsetWindow(700f, 100f, heightsAt1, contentPaddingPx = 8f)
        val windowAt2 = tileItemsInOffsetWindow(1400f, 100f, heightsAt2, contentPaddingPx = 8f)
        assertTrue(anchorAt1 in windowAt1)
        assertTrue(anchorAt2 in windowAt2)
    }
}

/** Plan-only decoder fake for the window tests; decoding is never invoked. */
private class FakeWindowDecoder(private val planFor: (Float) -> List<PageTile>) : PageImageDecoder {
    override val strategy: DecodeStrategy = DecodeStrategy.Region

    override fun plan(
        page: ComicPage,
        viewport: PageViewport,
        zoom: Float,
        continuous: Boolean,
    ): List<PageTile> = planFor(zoom)

    override suspend fun decode(request: PageDecodeRequest): DecodedPageImage =
        throw UnsupportedOperationException("plan-only fake")
}
