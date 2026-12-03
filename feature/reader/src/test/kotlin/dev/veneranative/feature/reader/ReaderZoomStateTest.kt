package dev.veneranative.feature.reader

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import dev.veneranative.core.image.decode.PageImageDecoder
import dev.veneranative.core.image.tiling.DecodeStrategy
import dev.veneranative.core.image.tiling.DecodedPageImage
import dev.veneranative.core.image.tiling.PageDecodeRequest
import dev.veneranative.core.image.tiling.PageRegion
import dev.veneranative.core.image.tiling.PageTile
import dev.veneranative.core.image.tiling.PageViewport
import dev.veneranative.core.model.ComicPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.math.abs
import kotlin.math.roundToInt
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
        // Padding-less content coordinates (U-47): item i starts at Σ heights before it.
        assertEquals(0 to 0, zoomScrollTarget(0f, heights, contentPaddingPx = 10f, viewportHeightPx = 100f))
        assertEquals(1 to 50, zoomScrollTarget(150f, heights, contentPaddingPx = 10f, viewportHeightPx = 100f))
        // total = 20 + 300 = 320, maxScroll = 220 -> last item, offset 220 - 200 = 20.
        assertEquals(2 to 20, zoomScrollTarget(500f, heights, contentPaddingPx = 10f, viewportHeightPx = 100f))
        assertEquals(0 to 0, zoomScrollTarget(50f, emptyList(), contentPaddingPx = 10f, viewportHeightPx = 100f))
    }

    @Test fun `absolute scroll offset sums the heights above the first visible item`() {
        // firstVisible=5, offset=-300: the item's content start is 500 (padding is NOT part of the
        // scroll coordinate, U-47), and its offset places it 300px above the viewport top, so the
        // viewport top sits at 500 + 300 = 800 — the exact landing point of requestScrollToItem(5, 300).
        assertEquals(800f, absoluteScrollOffsetPx(5, -300, List(6) { 100f }), 0f)
        // Defensive: an empty layout and a negative index must not crash or go negative. With no
        // items the viewport top sits at the content start (0 in the padding-less coordinate).
        assertEquals(0f, absoluteScrollOffsetPx(0, 0, emptyList()), 0f)
        assertEquals(0f, absoluteScrollOffsetPx(-1, 0, listOf(100f)), 0f)
    }

    @Test fun `zoom scroll target and absolute scroll offset are exact inverses`() {
        val heights = listOf(100f, 100f, 100f)
        val padding = 10f
        val viewportHeight = 100f
        val maxScroll = padding * 2f + heights.sum() - viewportHeight  // 220
        listOf(0f, 1f, 50f, 150f, 219f, 220f, 500f).forEach { target ->
            val (index, offset) = zoomScrollTarget(target, heights, padding, viewportHeight)
            val landed = heights.take(index).sum() + offset
            assertEquals(target.coerceIn(0f, maxScroll), landed, 0.01f)
            // The scroll reader is the exact inverse of the scroll target mapper (U-47).
            assertEquals(landed, absoluteScrollOffsetPx(index, -offset, heights), 0.01f)
        }
        // Single-item list, including the tail clamp (maxScroll = 20 + 100 - 100 = 20).
        listOf(0f, 50f, 500f).forEach { target ->
            val (index, offset) = zoomScrollTarget(target, listOf(100f), padding, viewportHeight)
            val landed = listOf(100f).take(index).sum() + offset
            assertEquals(target.coerceIn(0f, 20f), landed, 0.01f)
            assertEquals(landed, absoluteScrollOffsetPx(index, -offset, listOf(100f)), 0.01f)
        }
    }

    @Test fun `the zoom commit keeps the tapped content point at the tap for any scroll and tap`() {
        val state = ReaderZoomState()
        listOf(0f, 50f, 100f, 1000f).forEach { scroll ->
            listOf(0f, 25f, 50f, 75f, 100f).forEach { tapY ->
                val plan = state.computeCommit(
                    newScale = 2f,
                    relativeScale = 1f,
                    translationX = 0f,
                    translationY = 0f,
                    anchor = Offset(50f, tapY),
                    viewport = viewport,
                    scrollYPx = scroll,
                )
                // Post-commit screen y of the tapped point = 2 * layoutY - target scroll; it must
                // equal the tap — the user-visible "the content does not jump" criterion (U-47).
                // With the pre-U-47 padding errors the landing was off by +P and the point jumped.
                assertEquals(tapY, 2f * (scroll + tapY) - plan.targetScrollYPx, 0.01f)
            }
        }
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

    @Test fun `restore window translation seeds the pre-commit visual and ends at the identity state`() {
        val tap = Offset(80f, 30f)
        val oldOffsetX = 40f
        val oldScale = 2f
        val centreY = viewport.heightPx / 2f

        // Seed frame (r' = oldScale): pixel-identical to the pre-commit visual — the full committed
        // pan and the tap anchored vertically, so the backwards tween starts without a jump.
        val seed = restoreWindowTranslation(tap, viewport, oldOffsetX, oldScale, relativeScale = oldScale)
        assertEquals(oldOffsetX, seed.x, 0.01f)
        assertEquals((tap.y - centreY) * (1f - oldScale), seed.y, 0.01f)

        // End frame (r' = 1): exactly the identity state, so clearing the transient is invisible.
        val end = restoreWindowTranslation(tap, viewport, oldOffsetX, oldScale, relativeScale = 1f)
        assertEquals(0f, end.x, 0.01f)
        assertEquals(0f, end.y, 0.01f)

        // Intermediate frames interpolate the pan proportionally to the window slack, so the
        // translation never exceeds what the transient scale can cover: no letterbox bars.
        listOf(1.25f, 1.5f, 1.75f).forEach { r ->
            val window = restoreWindowTranslation(tap, viewport, oldOffsetX, oldScale, r)
            assertEquals(oldOffsetX * (r - 1f) / (oldScale - 1f), window.x, 0.01f)
            assertTrue(abs(window.x) <= viewport.widthPx * (r - 1f) / 2f + 0.01f)
            assertEquals((tap.y - centreY) * (1f - r), window.y, 0.01f)
        }
    }

    @Test fun `restore plan round-trips the scroll and applying it lands on the identity state`() {
        val state = ReaderZoomState()
        val tap = Offset(50f, 60f)
        val zoomedIn = state.toggleZoomAt(tap, viewport, scrollYPx = 1200f)
        assertEquals(2460f, zoomedIn.targetScrollYPx)

        // Planning the restore must not touch any state.
        val plan = state.planRestoreCommit(tap, viewport, scrollYPx = zoomedIn.targetScrollYPx)
        assertEquals(1f, plan.scale)
        assertEquals(0f, plan.offsetX)
        assertEquals(1200f, plan.targetScrollYPx, 0.01f)
        assertTrue(state.isZoomed)
        assertEquals(2f, state.scale)

        state.applyCommit(plan)
        assertEquals(1f, state.scale)
        assertEquals(0f, state.offsetX)
        assertFalse(state.isZoomed)
        assertFalse(state.isGesturing)
    }

    @Test fun `predicted item heights come from the shared planner and keep anchors stable across scales`() {
        val pages = listOf(
            ComicPage(index = 0, imageRef = "p0", widthPx = 800, heightPx = 1200),
            ComicPage(index = 1, imageRef = "p1", widthPx = 800, heightPx = 1200),
        )
        // Two tiles per page whose display heights scale with the zoom, like a real region plan.
        val decoder = FakePlanDecoder { zoom ->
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
        val padding = 8f

        val heightsAt1 = tileItemHeightsPxAt(pages, viewport, 1f, decoder, padding)
        val heightsAt2 = tileItemHeightsPxAt(pages, viewport, 2f, decoder, padding)
        assertEquals(listOf(608f, 608f, 608f, 608f), heightsAt1)
        assertEquals(listOf(1208f, 1208f, 1208f, 1208f), heightsAt2)
        // The prediction is exactly what the layout derives from the same planner's tiles.
        val manual = pages.flatMap { decoder.plan(it, viewport, 1f, continuous = true) }
            .map { it.displayHeightPx + padding }
        assertEquals(manual, heightsAt1)

        // The same content point, expressed in the layout of each scale, resolves to the same
        // item through the predicted heights — the pre-scroll anchor of a commit lands on the
        // item the recomposition actually produces.
        val viewportHeightPx = 100f
        val contentPointAt1 = 700f
        val anchoredAt1 = zoomScrollTarget(contentPointAt1, heightsAt1, padding, viewportHeightPx)
        val anchoredAt2 = zoomScrollTarget(contentPointAt1 * 2f, heightsAt2, padding, viewportHeightPx)
        // Item 1 (the second tile of page 0) covers content [616, 1224] at 1x and [1216, 2424] at 2x;
        // the point at 700/1400 sits inside it at both scales.
        assertEquals(1, anchoredAt1.first)
        assertEquals(anchoredAt1.first, anchoredAt2.first)
    }

    @Test fun `plan gesture commit is pure until applyCommit mutates the state`() {
        val state = ReaderZoomState()
        state.beginGesture()
        state.updateGesture(Offset(75f, 50f), Offset.Zero, 2f, viewport, contentLayoutHeightPx = 100f)

        val plan = state.planGestureCommit(Offset(75f, 50f), viewport, scrollYPx = 0f)
        requireNotNull(plan)
        assertEquals(2f, plan.scale)
        assertEquals(50f, plan.targetScrollYPx)
        // Nothing committed yet: the layout state and the transient are untouched.
        assertEquals(1f, state.scale)
        assertEquals(0f, state.offsetX)
        assertTrue(state.isGesturing)

        state.applyCommit(plan)
        assertEquals(2f, state.scale)
        assertEquals(-25f, state.offsetX)
        assertFalse(state.isGesturing)
        assertEquals(1f, state.renderScale)
    }

    @Test fun `cancelling the zoom during the prefetch await leaves the transient uncommitted`() {
        runBlocking {
            // A prefetch that never completes pins the animation in the await right before the
            // commit; the manual frame clock drives the tween deterministically.
            val never = CompletableDeferred<Unit>()
            val clock = ManualFrameClock()
            val prefetchStarted = CompletableDeferred<Unit>()
            val state = ReaderZoomState()

            val job = launch(clock) {
                state.animateToggleZoom(
                    tap = Offset(75f, 50f),
                    viewport = viewport,
                    scrollYPx = 0f,
                    contentLayoutHeightPx = 100f,
                    prefetch = {
                        prefetchStarted.complete(Unit)
                        listOf(never)
                    },
                )
            }
            prefetchStarted.await()
            // Frame times past the 250 ms tween duration, so the transient reaches its final
            // ratio and the animation parks in the prefetch await.
            listOf(0L, 16L, 100L, 500L, 500L, 500L).forEach { frameMillis ->
                clock.tick(frameMillis * 1_000_000L)
                yield()
            }
            // The tween has finished but nothing is committed yet: the layout state is untouched.
            assertEquals(2f, state.gestureScale)
            assertEquals(1f, state.scale)
            assertEquals(0f, state.offsetX)

            // Cancelling here must rethrow the cancellation at the prefetch await (U-46): a
            // cancelled animation must not run its non-suspending commit calls afterwards.
            job.cancel()
            job.join()

            assertEquals(1f, state.scale)
            assertEquals(0f, state.offsetX)
            assertEquals(2f, state.gestureScale)
            assertTrue(state.isGesturing)
            assertFalse(state.isZoomed)
        }
    }
}

/** Frame clock that advances only when the test ticks it, making the tween deterministic. */
private class ManualFrameClock : MonotonicFrameClock {
    private val frames = Channel<Long>(capacity = 8)

    suspend fun tick(frameTimeNanos: Long) {
        frames.send(frameTimeNanos)
    }

    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(frames.receive())
}

/** Plan-only decoder fake for the shared-planner tests; decoding is never invoked. */
private class FakePlanDecoder(private val planFor: (Float) -> List<PageTile>) : PageImageDecoder {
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
