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

    @Test fun `layout mapping preserves the page point across different tile counts`() {
        val fitted = ZoomStrip(listOf(100f, 100f), listOf(100f, 100f), 8f, pagePaddingPx = 4f)
        val zoomed = ZoomStrip(listOf(100f, 100f, 100f, 100f), listOf(200f, 200f), 8f, pagePaddingPx = 4f)

        // The anchor is halfway into the second page. Page and list padding stay fixed.
        assertEquals(320f, fitted.mapScreenContentY(170f, zoomed), 0.01f)
        assertEquals(170f, zoomed.mapScreenContentY(320f, fitted), 0.01f)
    }

    @Test fun `rebasing a zoomed pinch keeps the visual scale and allows shrinking without a smaller layer`() {
        val state = ReaderZoomState()
        state.toggleZoomAt(Offset(75f, 50f), viewport, scrollYPx = 0f)
        state.rebaseGesture(ZoomCommitPlan(1f, 0f, 0f), translationY = 10f)
        assertEquals(2f, state.renderScale)
        assertEquals(-25f, state.gestureOffsetX)
        assertEquals(10f, state.gestureOffsetY)

        state.updateGesture(Offset(75f, 50f), Offset.Zero, 0.65f, viewport, 300f)
        assertEquals(1.3f, state.renderScale, 0.001f)
        assertTrue(abs(state.gestureOffsetX) <= 15.001f)
        state.updateGesture(Offset(75f, 50f), Offset.Zero, 0.5f, viewport, 300f)
        assertEquals(1f, state.renderScale)
        assertEquals(0f, state.gestureOffsetX)
    }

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
        assertEquals(0f, state.gestureOffsetY, 0.01f)

        // Mid-pinch at r=2 with gestureOffsetX=100: the parent scale doubles a child translation,
        // so the tile must apply 50 to keep the on-screen displacement at 100.
        state.beginGesture()
        state.updateGesture(Offset(50f, 50f), Offset.Zero, 2f, viewport, contentLayoutHeightPx = 400f)
        assertEquals(2f, state.renderScale)
        state.updateGesture(Offset(50f, 50f), Offset(100f, 0f), 1f, viewport, contentLayoutHeightPx = 400f)
        assertEquals(100f, state.gestureOffsetX)
        assertEquals(50f, state.tileTranslationX, 0.01f)
        assertEquals(0f, state.gestureOffsetY, 0.01f)
    }

    @Test fun `double tap restore rebases from the landed position before the first frame`() = runBlocking {
        val state = ReaderZoomState()
        val tap = Offset(75f, 75f)
        state.toggleZoomAt(tap, viewport, scrollYPx = 0f)
        val clock = ManualFrameClock()

        val job = launch(clock) {
            state.animateToggleZoom(
                tap = tap,
                viewport = viewport,
                readViewport = { ZoomViewport(75f) },
                resolveY = { _, _, _ -> ZoomVerticalLanding(scrollY = 0f, screenY = 80f) },
            )
        }
        yield()

        assertEquals(1f, state.scale)
        assertEquals(2f, state.renderScale)
        assertEquals(-25f, state.gestureOffsetX)
        // Viewport centre + (landing point - centre) * 2 + seed translation = original tap.
        assertEquals(75f, 50f + (80f - 50f) * state.renderScale + state.gestureOffsetY)

        listOf(0L, 100L, 500L).forEach { clock.tick(it * 1_000_000L) }
        job.join()
        assertEquals(1f, state.renderScale)
        assertEquals(0f, state.gestureOffsetX)
        assertEquals(0f, state.gestureOffsetY)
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
        assertEquals(listOf(604f, 604f, 604f, 604f), heightsAt1)
        assertEquals(listOf(1204f, 1204f, 1204f, 1204f), heightsAt2)
        // The prediction is exactly what the layout derives from the same planner's tiles.
        val manual = pages.flatMap { decoder.plan(it, viewport, 1f, continuous = true) }
            .map { it.displayHeightPx + padding / 2f }
        assertEquals(manual, heightsAt1)

        // The same content point, expressed in the layout of each scale, resolves to the same
        // item through the predicted heights — the pre-scroll anchor of a commit lands on the
        // item the recomposition actually produces.
        val viewportHeightPx = 100f
        val contentPointAt1 = 700f
        val anchoredAt1 = zoomScrollTarget(contentPointAt1, heightsAt1, padding, viewportHeightPx)
        val anchoredAt2 = zoomScrollTarget(contentPointAt1 * 2f, heightsAt2, padding, viewportHeightPx)
        // Item 1 (the second tile of page 0) covers content [604, 1208] at 1x and [1204, 2408] at 2x;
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

    @Test fun `zoom landing includes the position remaining after the list clamps at the end`() {
        val strip = ZoomStrip(listOf(220f), listOf(220f), 8f, pagePaddingPx = 0f)
        assertEquals(ZoomVerticalLanding(136f, 94f), strip.resolveLanding(230f, 75f, 100f))
    }

    @Test fun `zoom refreshes the landing and visible prefetch when a following page loads`() = runBlocking {
        val tap = Offset(50f, 60f)
        val state = ReaderZoomState()
        val clock = ManualFrameClock()
        val prefetched = mutableListOf<ZoomCommitPlan>()
        val committed = mutableListOf<ZoomCommitPlan>()
        val originalDecode = CompletableDeferred<Unit>()
        val refreshedDecode = CompletableDeferred<Unit>()
        val addedTileDecode = CompletableDeferred<Unit>()
        var currentViewport = ZoomViewport(0f, layoutRevision = 0)

        val job = launch(clock) {
            state.animateToggleZoom(
                tap = tap,
                viewport = viewport,
                readViewport = { currentViewport },
                resolveY = { _, contentY, anchorY -> ZoomVerticalLanding(2 * contentY - anchorY, anchorY) },
                preScroll = { committed += it },
                prefetch = {
                    prefetched += it
                    listOf(listOf(originalDecode, refreshedDecode, addedTileDecode)[prefetched.lastIndex])
                },
            )
        }
        listOf(0L, 16L, 500L).forEach { clock.tick(it * 1_000_000L); yield() }
        assertEquals(listOf(60f), prefetched.map { it.targetScrollYPx })

        // The following page resolves while the tween is waiting on the old window. Its layout
        // refresh also moves the real list offset, so reusing the first landing would jump.
        currentViewport = ZoomViewport(12f, layoutRevision = 1)
        originalDecode.complete(Unit)
        yield()
        assertEquals(listOf(60f, 84f), prefetched.map { it.targetScrollYPx })
        assertTrue(committed.isEmpty())

        currentViewport = currentViewport.copy(layoutRevision = 2)
        refreshedDecode.complete(Unit)
        yield()
        assertEquals(listOf(60f, 84f, 84f), prefetched.map { it.targetScrollYPx })
        assertTrue(committed.isEmpty())
        addedTileDecode.complete(Unit)
        job.join()
        assertEquals(listOf(84f), committed.map { it.targetScrollYPx })
        assertEquals(2f, state.scale)
    }

    @Test fun `zoom refresh corrects from the clamped landing instead of the tap point`() = runBlocking {
        val tap = Offset(50f, 60f)
        val state = ReaderZoomState()
        val clock = ManualFrameClock()
        var currentViewport = ZoomViewport(0f, layoutRevision = 0)
        // The strip is short, so the first landing is clamped to 90 rather than the tap's 60.
        var refreshedScreenY = 90f
        var gestureAtPreScroll = Float.NaN
        val committed = mutableListOf<ZoomCommitPlan>()
        var prefetchCount = 0
        val firstDecode = CompletableDeferred<Unit>()
        val refreshedDecode = CompletableDeferred<Unit>()

        val job = launch(clock) {
            state.animateToggleZoom(
                tap = tap,
                viewport = viewport,
                readViewport = { currentViewport },
                resolveY = { _, _, _ -> ZoomVerticalLanding(scrollY = 0f, screenY = refreshedScreenY) },
                preScroll = {
                    gestureAtPreScroll = state.gestureOffsetY
                    committed += it
                },
                prefetch = {
                    prefetchCount++
                    listOf(if (prefetchCount == 1) firstDecode else refreshedDecode)
                },
            )
        }

        // The 250 ms tween ends with endY derived from screenY=90:
        // endY = 90 - 50 - (60 - 50) * 2 = 20.
        listOf(0L, 16L, 500L).forEach { clock.tick(it * 1_000_000L); yield() }
        assertEquals(1, prefetchCount)
        assertTrue(gestureAtPreScroll.isNaN())

        // A page resolves and the clamped landing moves to 70 while the tween is parked.
        currentViewport = ZoomViewport(12f, layoutRevision = 1)
        refreshedScreenY = 70f
        firstDecode.complete(Unit)
        yield()
        assertEquals(2, prefetchCount)
        refreshedDecode.complete(Unit)
        yield()

        // Drive the 100 ms landing adjustment to completion.
        listOf(600L, 700L, 800L).forEach { clock.tick(it * 1_000_000L); yield() }
        job.join()

        // Correct correction is 70 - 90 = -20, leaving gestureOffsetY at 0. Subtracting tap.y
        // instead would add +10 and leave that residual jump visible at the commit (U-54).
        assertEquals(0f, gestureAtPreScroll, 0.01f)
        assertEquals(listOf(0f), committed.map { it.targetScrollYPx })
        assertEquals(2f, state.scale)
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
                    readViewport = { ZoomViewport(0f) },
                    resolveY = { _, _, _ -> ZoomVerticalLanding(scrollY = 0f, screenY = 43f) },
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
            assertEquals(-7f, state.gestureOffsetY, 0.01f)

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

    @Test
    fun `previous chapter boundary scroll lands on the end of the prepended chapter`() {
        val heights = listOf(200f, 300f, 400f)
        // Previous chapter occupies items 0..1; the current chapter starts at item 2.
        assertEquals(1 to 250, previousChapterBoundaryScroll(2, heights, 8f, 100f))
        assertNull(previousChapterBoundaryScroll(0, heights, 8f, 100f))
        assertNull(previousChapterBoundaryScroll(-1, heights, 8f, 100f))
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
