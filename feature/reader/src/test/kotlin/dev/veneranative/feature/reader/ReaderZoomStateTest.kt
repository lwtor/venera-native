package dev.veneranative.feature.reader

import androidx.compose.ui.geometry.Offset
import dev.veneranative.core.image.tiling.PageViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderZoomStateTest {
    private val viewport = PageViewport(100, 100)

    @Test fun `horizontal pan is ignored at minimum scale so parent scrolling stays available`() {
        val state = ReaderZoomState()
        state.panHorizontal(40f, viewport)
        assertFalse(state.isZoomed)
        assertEquals(0f, state.offsetX)
    }

    @Test fun `double tap zooms to two times keeping the tap anchored and toggles back`() {
        val state = ReaderZoomState()
        val tap = Offset(75f, 50f)

        val commit = state.toggleZoomAt(tap, viewport, scrollYPx = 0f)

        requireNotNull(commit)
        assertEquals(2f, commit.scale)
        assertEquals(-25f, state.offsetX)
        // The tapped content point (base y=50) lands at 2x layout y=100; scrolling to 50 keeps it at screen y=50.
        assertEquals(50f, commit.targetScrollYPx)
        assertTrue(state.isZoomed)
        assertFalse(state.isGesturing)

        val back = state.toggleZoomAt(tap, viewport, scrollYPx = commit.targetScrollYPx)

        requireNotNull(back)
        assertEquals(1f, back.scale)
        assertEquals(0f, state.offsetX)
        assertEquals(0f, back.targetScrollYPx)
        assertFalse(state.isZoomed)
    }

    @Test fun `double tap near the top anchors above the centre instead of a fixed middle region`() {
        val state = ReaderZoomState()
        val commit = state.toggleZoomAt(Offset(50f, 10f), viewport, scrollYPx = 0f)
        requireNotNull(commit)
        // base y=10 -> 2x layout y=20; scroll to 20-10=10 keeps the tap at screen y=10.
        assertEquals(10f, commit.targetScrollYPx)
    }

    @Test fun `double tap deep in the strip anchors to the deep content point, not the first page`() {
        val state = ReaderZoomState()
        val tap = Offset(50f, 60f)

        val commit = state.toggleZoomAt(tap, viewport, scrollYPx = 1200f)

        requireNotNull(commit)
        assertEquals(2f, commit.scale)
        // layoutY = 1200 + (60 - 50 - 0)/1 + 50 = 1260; baseY = 1260; target = 1260*2 - 60 = 2460.
        // The pre-U-43 bug fed currentScrollY() with only the first visible item's offset, which
        // collapsed this to near 0 and jumped the reader back to the first page.
        assertEquals(2460f, commit.targetScrollYPx)

        val back = state.toggleZoomAt(tap, viewport, scrollYPx = commit.targetScrollYPx)

        requireNotNull(back)
        assertEquals(1f, back.scale)
        // Zoom out returns to the original deep scroll: layoutY = 2460 + (60-50)/1 + 50 = 2520;
        // baseY = 2520/2 = 1260; target = 1260 - 60 = 1200 — an exact round trip of the scroll.
        assertEquals(1200f, back.targetScrollYPx, 0.01f)
    }

    @Test fun `pinch keeps the centroid anchored and commits to layout`() {
        val state = ReaderZoomState()
        state.beginGesture()
        state.updateGesture(Offset(75f, 50f), Offset.Zero, 2f, viewport, contentLayoutHeightPx = 100f)

        assertEquals(2f, state.gestureScale)
        assertEquals(2f, state.renderScale)
        assertTrue(state.isGesturing)

        val commit = state.commitGesture(Offset(75f, 50f), viewport, scrollYPx = 0f)
        requireNotNull(commit)
        assertEquals(2f, commit.scale)
        assertEquals(-25f, state.offsetX)
        assertEquals(50f, commit.targetScrollYPx)
        assertFalse(state.isGesturing)
        assertEquals(1f, state.renderScale)
    }

    @Test fun `pinch that does not change scale only applies horizontal pan`() {
        val state = ReaderZoomState()
        state.toggleZoomAt(Offset(50f, 50f), viewport, scrollYPx = 0f)
        state.beginGesture()
        state.updateGesture(Offset(50f, 50f), Offset(30f, 0f), 1f, viewport, contentLayoutHeightPx = 200f)
        val commit = state.commitGesture(Offset(50f, 50f), viewport, scrollYPx = 0f)
        assertNull(commit)
        assertEquals(2f, state.scale)
        assertEquals(30f, state.offsetX)
    }

    @Test fun `zoomed horizontal pan clamps to the content bounds`() {
        val state = ReaderZoomState()
        state.toggleZoomAt(Offset(50f, 50f), viewport, scrollYPx = 0f)
        state.panHorizontal(500f, viewport)
        assertEquals(50f, state.offsetX)
        state.panHorizontal(-500f, viewport)
        assertEquals(-50f, state.offsetX)
    }

    @Test fun `pinch back to minimum resets translation`() {
        val state = ReaderZoomState()
        state.beginGesture()
        state.updateGesture(Offset(50f, 50f), Offset.Zero, 2f, viewport, contentLayoutHeightPx = 100f)
        state.updateGesture(Offset(50f, 50f), Offset.Zero, 0.1f, viewport, contentLayoutHeightPx = 100f)
        assertEquals(1f, state.gestureScale)
        assertEquals(0f, state.gestureOffsetX)
        assertEquals(0f, state.gestureOffsetY)
    }

    @Test fun `scroll target maps an absolute offset to an item and clamps to the range`() {
        val heights = listOf(100f, 100f, 100f)
        assertEquals(0 to 0, zoomScrollTarget(0f, heights, contentPaddingPx = 10f, viewportHeightPx = 100f))
        assertEquals(1 to 40, zoomScrollTarget(150f, heights, contentPaddingPx = 10f, viewportHeightPx = 100f))
        // total = 20 + 300 = 320, maxScroll = 220 -> last item, offset 10.
        assertEquals(2 to 10, zoomScrollTarget(500f, heights, contentPaddingPx = 10f, viewportHeightPx = 100f))
        assertEquals(0 to 0, zoomScrollTarget(50f, emptyList(), contentPaddingPx = 10f, viewportHeightPx = 100f))
    }

    @Test fun `absolute scroll offset sums the heights above the first visible item`() {
        // firstVisible=5, offset=-300: the item's content start is 10 + 500 = 510, and its offset
        // places it 300px above the viewport top, so the viewport top sits at 510 + 300 = 810.
        assertEquals(
            810f,
            absoluteScrollOffsetPx(5, -300, List(6) { 100f }, contentPaddingPx = 10f),
            0f,
        )
        // Defensive: an empty layout and a negative index must not crash or go negative. With no
        // items the viewport top sits at the content start (the padding itself).
        assertEquals(10f, absoluteScrollOffsetPx(0, 0, emptyList(), contentPaddingPx = 10f), 0f)
        assertEquals(10f, absoluteScrollOffsetPx(-1, 0, listOf(100f), contentPaddingPx = 10f), 0f)
    }

    @Test fun `tile translations are compensated for the render scale and continuous with the commit`() {
        val state = ReaderZoomState()

        // Idle: renderScale == 1, so the tile translation equals the committed pan, and Y is 0.
        state.toggleZoomAt(Offset(50f, 50f), viewport, scrollYPx = 0f)
        assertEquals(state.offsetX, state.tileTranslationX, 0.01f)
        assertEquals(0f, state.tileTranslationY, 0.01f)

        // Mid-pinch at r=2 with gestureOffsetX=100: the parent scale doubles a child translation,
        // so the tile must apply 50 to keep the on-screen displacement at 100.
        state.beginGesture()
        state.updateGesture(Offset(50f, 50f), Offset.Zero, 2f, viewport, contentLayoutHeightPx = 400f)
        assertEquals(2f, state.renderScale)
        state.updateGesture(Offset(50f, 50f), Offset(100f, 0f), 1f, viewport, contentLayoutHeightPx = 400f)
        assertEquals(100f, state.gestureOffsetX)
        assertEquals(50f, state.tileTranslationX, 0.01f)
        assertEquals(0f, state.tileTranslationY, 0.01f)
    }

    @Test fun `double tap window translation keeps the tap over the same content point at any ratio`() {
        val tap = Offset(70f, 60f)
        val committedOffsetX = 30f
        val centreX = viewport.widthPx / 2f
        val centreY = viewport.heightPx / 2f
        listOf(1f, 1.5f, 2f).forEach { ratio ->
            val v = doubleTapWindowTranslation(tap, viewport, committedOffsetX, ratio)
            // The transient transform is centre + (p - centre) * r + v; the content point under the
            // tap at rest is P = (tap.x - committedOffsetX, tap.y), and it must map back to the tap.
            val mappedX = centreX + (tap.x - committedOffsetX - centreX) * ratio + v.x
            val mappedY = centreY + (tap.y - centreY) * ratio + v.y
            assertEquals(tap.x, mappedX, 0.01f)
            assertEquals(tap.y, mappedY, 0.01f)
        }
        // At r=1 the translation equals the committed state, so an animation starts seamless.
        val start = doubleTapWindowTranslation(tap, viewport, committedOffsetX, 1f)
        assertEquals(committedOffsetX, start.x, 0.01f)
        assertEquals(0f, start.y, 0.01f)
    }
}
