package dev.veneranative.feature.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import dev.veneranative.core.image.tiling.PageViewport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.awaitAll
import kotlin.math.abs
import kotlin.math.roundToInt

/** Tolerance below which a scale is considered unchanged, shared by the window-translation helpers. */
private const val WINDOW_SCALE_EPSILON = 0.01f

/**
 * Pan and zoom state of the reader viewport.
 *
 * Zoom is committed to *layout*, not applied as a draw-only transform: [scale] is the scale the
 * tiles are planned and decoded at, and vertical browsing is the real list scroll, so content the
 * reader pans to is always composed and decoded instead of turning blank. [offsetX] is the
 * committed horizontal pan, in screen pixels, applied on the tiles by the canvas (see
 * [tileTranslationX]).
 *
 * While a pinch is active a transient transform ([gestureScale] / [gestureOffsetX] / [gestureOffsetY])
 * gives smooth finger-following feedback on top of the committed layout; when the gesture ends it is
 * committed back into [scale] / [offsetX] and the list is re-anchored so the content point under the
 * finger stays put. A double tap runs the same transient transform as a short tween
 * ([animateToggleZoom]) and commits it at the end of the animation.
 *
 * U-44 makes every commit atomic: callers first [planGestureCommit] / [computeCommit] a
 * [ZoomCommitPlan] (pure, no state is written), pre-scroll the list to the anchor using item
 * heights predicted at the plan's scale, and only then [applyCommit] — the anchor request and the
 * scale mutation land in the same frame, so no stale-scroll frame is ever rendered.
 *
 * This is viewer state, not reader state: it lives inside the composition, is never put into
 * [ReaderUiState] and holds no pixels.
 */
@Stable
class ReaderZoomState {

    /** Scale the tiles are laid out and decoded at. */
    var scale: Float by mutableStateOf(MIN_SCALE)
        private set

    /** Committed horizontal translation, in screen pixels. */
    var offsetX: Float by mutableStateOf(0f)
        private set

    /** Absolute visual scale during a pinch; equals [scale] when idle. */
    var gestureScale: Float by mutableStateOf(MIN_SCALE)
        private set

    var gestureOffsetX: Float by mutableStateOf(0f)
        private set

    var gestureOffsetY: Float by mutableStateOf(0f)
        private set

    /** True while the page is zoomed in, which is when horizontal panning takes over. */
    val isZoomed: Boolean get() = scale > MIN_SCALE + SCALE_EPSILON

    /** True while a pinch transform (or double-tap animation) is active and has not been committed. */
    val isGesturing: Boolean
        get() = abs(gestureScale - scale) > SCALE_EPSILON ||
            abs(gestureOffsetX - offsetX) > 0.5f ||
            abs(gestureOffsetY) > 0.5f

    /** graphicsLayer scale multiplier over the committed layout (1 when idle). */
    val renderScale: Float get() = gestureScale / scale

    /**
     * Horizontal translation each tile must apply, compensated for the canvas node's [renderScale].
     *
     * The list node scales by [renderScale] and clips content to its own bounds, so a translation on
     * the node itself would move the already-clipped window and expose the background (U-43). Panning
     * is therefore applied on the tiles, inside the scaled layer: the parent multiplies a child
     * translation by [renderScale], so dividing by it keeps the on-screen displacement equal to
     * [gestureOffsetX] (window semantics). While idle [renderScale] is 1 and this equals [offsetX],
     * the committed pan, so the visual is continuous across a commit.
     */
    val tileTranslationX: Float
        get() = if (renderScale > TILE_TRANSLATION_EPSILON) gestureOffsetX / renderScale else gestureOffsetX

    /** Vertical counterpart of [tileTranslationX]; zero while idle. */
    val tileTranslationY: Float
        get() = if (renderScale > TILE_TRANSLATION_EPSILON) gestureOffsetY / renderScale else gestureOffsetY

    fun beginGesture() {
        gestureScale = scale
        gestureOffsetX = offsetX
        gestureOffsetY = 0f
    }

    /** Updates the transient pinch transform, keeping [centroid] anchored. */
    fun updateGesture(
        centroid: Offset,
        pan: Offset,
        zoomFactor: Float,
        viewport: PageViewport,
        contentLayoutHeightPx: Float,
    ) {
        val previous = gestureScale
        gestureScale = (gestureScale * zoomFactor).coerceIn(MIN_SCALE, MAX_SCALE)
        if (gestureScale <= MIN_SCALE + SCALE_EPSILON) {
            gestureScale = MIN_SCALE
            gestureOffsetX = 0f
            gestureOffsetY = 0f
            return
        }
        val factor = gestureScale / previous
        val pivotX = viewport.widthPx / 2f
        val pivotY = viewport.heightPx / 2f
        val limitX = viewport.widthPx * (gestureScale - 1f) / 2f
        gestureOffsetX = (gestureOffsetX * factor + (centroid.x - pivotX) * (1f - factor) + pan.x)
            .coerceIn(-limitX, limitX)
        val visualHeight = contentLayoutHeightPx * (gestureScale / scale)
        val limitY = ((visualHeight - viewport.heightPx) / 2f).coerceAtLeast(0f)
        gestureOffsetY = (gestureOffsetY * factor + (centroid.y - pivotY) * (1f - factor) + pan.y)
            .coerceIn(-limitY, limitY)
    }

    /**
     * Plans the commit of the transient pinch into layout without writing any state.
     *
     * Returns the plan that keeps [anchor] — the gesture centroid — over the same content point in
     * the new layout, or null when the scale did not change and only the horizontal pan needs
     * applying (call [applyPanOnlyCommit] for that case). The caller must [applyCommit] the plan,
     * ideally after pre-scrolling the list to [ZoomCommitPlan.targetScrollYPx] (U-44 atomic commit).
     */
    internal fun planGestureCommit(
        anchor: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
    ): ZoomCommitPlan? {
        val newScale = gestureScale
        if (abs(newScale - scale) <= SCALE_EPSILON) return null
        return computeCommit(
            newScale = newScale,
            relativeScale = gestureScale / scale,
            translationX = gestureOffsetX,
            translationY = gestureOffsetY,
            anchor = anchor,
            viewport = viewport,
            scrollYPx = scrollYPx,
        )
    }

    /**
     * Commits the transient pinch into layout. Returns the new scale and the absolute scroll offset
     * (in the new layout) that keeps [anchor] over the same content point, or null when the scale
     * did not change and only the horizontal pan needs applying.
     *
     * Convenience over [planGestureCommit] + [applyCommit]: use the split API instead when the
     * scroll must be anchored atomically with the scale mutation (U-44).
     */
    fun commitGesture(
        anchor: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
    ): ZoomCommit? {
        val plan = planGestureCommit(anchor, viewport, scrollYPx)
        if (plan == null) {
            applyPanOnlyCommit(viewport)
            return null
        }
        applyCommit(plan)
        return plan.toCommit()
    }

    /**
     * Commits the scale-preserving part of a gesture: clamps the transient horizontal pan into
     * [offsetX] and resets the transient transform to the committed state. This is the null-plan
     * branch of [planGestureCommit]; it writes no other layout state.
     */
    fun applyPanOnlyCommit(viewport: PageViewport) {
        offsetX = gestureOffsetX.coerceIn(horizontalLimit(viewport, scale))
        gestureScale = scale
        gestureOffsetX = offsetX
        gestureOffsetY = 0f
    }

    /**
     * Plans the double-tap restore to the fitted size without writing any state.
     *
     * The plan is computed against the committed layout with [tap] as the anchor: at the restored
     * scale the horizontal pan is necessarily 0 (a width-fitted page has no slack), and
     * [ZoomCommitPlan.targetScrollYPx] keeps the tapped content point at the same screen height.
     */
    internal fun planRestoreCommit(
        tap: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
    ): ZoomCommitPlan = computeCommit(
        newScale = MIN_SCALE,
        relativeScale = 1f,
        translationX = offsetX,
        translationY = 0f,
        anchor = tap,
        viewport = viewport,
        scrollYPx = scrollYPx,
    )

    /** Toggles between fitted size and 2x zoom, keeping the tapped point under the finger. */
    fun toggleZoomAt(
        tap: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
    ): ZoomCommit {
        val newScale = if (isZoomed) MIN_SCALE else DOUBLE_TAP_SCALE
        val plan = computeCommit(
            newScale = newScale,
            relativeScale = 1f,
            translationX = offsetX,
            translationY = 0f,
            anchor = tap,
            viewport = viewport,
            scrollYPx = scrollYPx,
        )
        applyCommit(plan)
        return plan.toCommit()
    }

    /**
     * Animates the double-tap zoom as a transient transform, then commits it to layout.
     *
     * Two directions with different commit strategies (U-44):
     *
     * - Zoom in: the commit target is computed up front without touching state; the transient
     *   [renderScale] tweens toward the target ratio while the temporary offsets follow
     *   [zoomWindowTranslation], which keeps the tapped content point under the tap at every frame.
     *   At the final ratio the transient values equal the post-commit visual, so [preScroll] +
     *   [applyCommit] at the end of the animation are seamless and land in one frame — no stale
     *   scroll frame can jump the page (the U-44 "jump after the animation" defect).
     * - Restore: the commit happens *first* (with the pre-scroll anchor in the same frame), and the
     *   tween then plays *backwards* from a seed transient that reproduces the pre-commit visual
     *   pixel-identically down to the identity state, following [restoreWindowTranslation]. The
     *   window translation shrinks proportionally with the ratio, so no letterbox bars can appear
     *   mid-animation (the U-44 "white bars while restoring" defect), and the final frame equals
     *   the committed state, so clearing the transient is invisible.
     *
     * If the coroutine is cancelled mid-animation the transient values stay as they are: a following
     * gesture commits them atomically ([planGestureCommit] → pre-scroll → [applyCommit]) and
     * continues from exactly what is on screen instead of snapping back.
     *
     * U-45: [prefetch] is called once with the commit plan before the tween starts, so the
     * target-scale tiles of the post-commit viewport decode in parallel with the 250 ms animation
     * and the commit frame hits the cache instead of flashing a spinner.
     */
    internal suspend fun animateToggleZoom(
        tap: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
        contentLayoutHeightPx: Float,
        preScroll: (ZoomCommitPlan) -> Unit = {},
        prefetch: (ZoomCommitPlan) -> List<Deferred<Unit>> = { emptyList() },
        onCommit: (ZoomCommit) -> Unit = {},
    ) {
        if (isZoomed) {
            animateRestoreZoom(tap, viewport, scrollYPx, contentLayoutHeightPx, preScroll, onCommit)
        } else {
            animateZoomIn(tap, viewport, scrollYPx, contentLayoutHeightPx, preScroll, prefetch, onCommit)
        }
    }

    /** Single-finger horizontal pan while zoomed; vertical browsing is the list's own scroll. */
    fun panHorizontal(deltaXPx: Float, viewport: PageViewport) {
        val limit = horizontalLimit(viewport, scale)
        offsetX = (offsetX + deltaXPx).coerceIn(limit)
        gestureOffsetX = offsetX
    }

    /** Drops any transient transform without committing (e.g. the page stopped being current). */
    fun cancelGesture() {
        gestureScale = scale
        gestureOffsetX = offsetX
        gestureOffsetY = 0f
    }

    /** Zoom-in branch of [animateToggleZoom]: transient tween first, atomic commit at the end. */
    private suspend fun animateZoomIn(
        tap: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
        contentLayoutHeightPx: Float,
        preScroll: (ZoomCommitPlan) -> Unit,
        prefetch: (ZoomCommitPlan) -> List<Deferred<Unit>>,
        onCommit: (ZoomCommit) -> Unit,
    ) {
        // Anchored against the *current* visual: from rest the transient equals the committed
        // state (identical inputs to [toggleZoomAt]); a re-tap mid-animation anchors against the
        // transient visual it interrupted, so the new target stays under the finger.
        val startRatio = gestureScale / scale
        val plan = computeCommit(
            newScale = DOUBLE_TAP_SCALE,
            relativeScale = startRatio,
            translationX = gestureOffsetX,
            translationY = gestureOffsetY,
            anchor = tap,
            viewport = viewport,
            scrollYPx = scrollYPx,
        )
        // U-45: decode the target-scale tiles of the post-commit viewport in parallel with the
        // tween, so the commit frame finds them in the cache instead of flashing a spinner. A
        // cancelled animation cancels the prefetches with it (see ZoomableCanvas).
        val prefetchJobs = prefetch(plan)
        // The committed-layout point under the tap, relative to the viewport centre; the window
        // translation keeps this point under the tap at every frame of the tween. From rest this
        // reduces to the U-43 double-tap anchor (see [zoomWindowTranslation]).
        val centreX = viewport.widthPx / 2f
        val centreY = viewport.heightPx / 2f
        val anchorFromCentre = Offset(
            x = (tap.x - centreX - gestureOffsetX) / startRatio,
            y = (tap.y - centreY - gestureOffsetY) / startRatio,
        )
        // Starting from the current transient ratio lets a re-tap mid-animation continue smoothly;
        // from rest the ratio is 1 and the first frame equals the idle state.
        val ratio = Animatable(startRatio)
        ratio.animateTo(
            targetValue = plan.scale / scale,
            animationSpec = tween(DOUBLE_TAP_ANIMATION_MILLIS, easing = FastOutSlowInEasing),
        ) {
            val frame = value
            gestureScale = (scale * frame).coerceIn(MIN_SCALE, MAX_SCALE)
            val window = zoomWindowTranslation(tap, viewport, anchorFromCentre, frame)
            gestureOffsetX = window.x.coerceIn(horizontalLimit(viewport, gestureScale))
            val visualHeight = contentLayoutHeightPx * (gestureScale / scale)
            val limitY = ((visualHeight - viewport.heightPx) / 2f).coerceAtLeast(0f)
            gestureOffsetY = window.y.coerceIn(-limitY, limitY)
        }
        // The prefetches usually finish inside the tween; awaiting them before the commit keeps the
        // first committed frame decoded. A failed prefetch is swallowed here — its tile falls back
        // to its own spinner/retry path — and committing is never delayed by more than the
        // in-flight decodes (the visual stays on the tween's final frame meanwhile). Cancellation is
        // rethrown, so a cancelled animation never commits the layout afterwards (U-46).
        prefetchJobs.awaitAllCancellable()
        // Atomic commit: the anchor request and the scale mutation land in the same frame, so the
        // last animated frame (which equals the post-commit visual) is followed directly by the
        // committed layout — no stale-scroll frame in between (U-44).
        preScroll(plan)
        applyCommit(plan)
        onCommit(plan.toCommit())
    }

    /** Restore branch of [animateToggleZoom]: atomic commit first, then a backwards tween. */
    private suspend fun animateRestoreZoom(
        tap: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
        contentLayoutHeightPx: Float,
        preScroll: (ZoomCommitPlan) -> Unit,
        onCommit: (ZoomCommit) -> Unit,
    ) {
        val oldScale = scale
        val oldOffsetX = offsetX
        val plan = planRestoreCommit(tap, viewport, scrollYPx)
        // Fix B (U-44): commit FIRST — pre-scroll anchor and scale mutation in one frame — then
        // animate the transient from a seed that reproduces the pre-commit visual exactly.
        preScroll(plan)
        applyCommit(plan)
        onCommit(plan.toCommit())
        // Seed the transient: renderScale == oldScale over the new (1x) layout and the window
        // translation of [restoreWindowTranslation] reproduces the pre-commit visual pixel for
        // pixel, so the first animated frame continues seamlessly from what was on screen.
        gestureScale = oldScale
        gestureOffsetX = oldOffsetX
        gestureOffsetY = (tap.y - viewport.heightPx / 2f) * (1f - oldScale)
        val ratio = Animatable(oldScale)
        ratio.animateTo(
            targetValue = MIN_SCALE,
            animationSpec = tween(DOUBLE_TAP_ANIMATION_MILLIS, easing = FastOutSlowInEasing),
        ) {
            val frame = value
            gestureScale = frame.coerceIn(MIN_SCALE, MAX_SCALE)
            val window = restoreWindowTranslation(tap, viewport, oldOffsetX, oldScale, frame)
            gestureOffsetX = window.x.coerceIn(horizontalLimit(viewport, gestureScale))
            // [contentLayoutHeightPx] was measured in the pre-commit (oldScale) layout; the
            // transient visual height at frame r' is that height converted to the 1x layout,
            // then scaled by r'.
            val visualHeight = contentLayoutHeightPx * frame / oldScale
            val limitY = ((visualHeight - viewport.heightPx) / 2f).coerceAtLeast(0f)
            gestureOffsetY = window.y.coerceIn(-limitY, limitY)
        }
        // The final frame already equals the committed state; settling explicitly keeps the
        // invariant that an idle [ReaderZoomState] never carries a transient.
        gestureScale = scale
        gestureOffsetX = offsetX
        gestureOffsetY = 0f
    }

    /**
     * Resolves a zoom commit without writing any state: the new layout scale and pan, plus the
     * absolute scroll offset (in the new layout) that keeps [anchor] over the same content point.
     *
     * The anchor point is recovered from the current visual (`centre + (p - centre)·relativeScale +
     * translation` maps a committed-layout point to the screen), converted to base (1x) units, and
     * re-placed in the new layout so it stays under the anchor.
     */
    internal fun computeCommit(
        newScale: Float,
        relativeScale: Float,
        translationX: Float,
        translationY: Float,
        anchor: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
    ): ZoomCommitPlan {
        val width = viewport.widthPx.toFloat()
        val height = viewport.heightPx.toFloat()
        // Content point under the anchor, expressed in the committed layout then in base (1x) units.
        val layoutY = scrollYPx + (anchor.y - height / 2f - translationY) / relativeScale + height / 2f
        val baseY = layoutY / scale
        val targetScrollYPx = baseY * newScale - anchor.y
        val leftOld = (width - width * scale) / 2f
        val layerX = (anchor.x - width / 2f - translationX) / relativeScale + width / 2f
        val baseX = (layerX - leftOld) / scale
        val leftNew = (width - width * newScale) / 2f
        val limit = horizontalLimit(viewport, newScale)
        val newOffsetX = (anchor.x - leftNew - baseX * newScale).coerceIn(limit)
        return ZoomCommitPlan(newScale, newOffsetX, targetScrollYPx)
    }

    /**
     * Applies a [ZoomCommitPlan] to the layout state in one shot. The caller should have
     * pre-scrolled the list to [ZoomCommitPlan.targetScrollYPx] (using heights predicted at
     * [ZoomCommitPlan.scale]) before calling this, so the anchor request and this mutation land in
     * the same frame (U-44 atomic commit).
     */
    internal fun applyCommit(plan: ZoomCommitPlan) {
        scale = plan.scale
        offsetX = plan.offsetX
        gestureScale = plan.scale
        gestureOffsetX = plan.offsetX
        gestureOffsetY = 0f
    }

    private fun horizontalLimit(viewport: PageViewport, atScale: Float): ClosedFloatingPointRange<Float> {
        val limit = viewport.widthPx * (atScale - 1f) / 2f
        return -limit..limit
    }

    companion object {
        const val MIN_SCALE = 1f
        const val DOUBLE_TAP_SCALE = 2f
        const val MAX_SCALE = 5f
        private const val SCALE_EPSILON = 0.01f

        /** Duration of the double-tap zoom tween (U-43: the toggle must not snap). */
        const val DOUBLE_TAP_ANIMATION_MILLIS = 250

        private const val TILE_TRANSLATION_EPSILON = 0.01f
    }
}

/** Result of committing a zoom: the new layout scale and the scroll offset that preserves the anchor. */
data class ZoomCommit(val scale: Float, val targetScrollYPx: Float)

/**
 * A fully resolved zoom commit plan, produced without writing any state.
 *
 * [scale] and [offsetX] are the layout state the caller must apply via
 * [ReaderZoomState.applyCommit]; [targetScrollYPx] is the absolute scroll offset (in the planned
 * layout) that keeps the gesture anchor over the same content point. Splitting plan from apply is
 * what makes the U-44 atomic commit possible: the list is pre-scrolled with heights predicted at
 * [scale] before the layout state mutates, so no stale-scroll frame is rendered.
 */
internal data class ZoomCommitPlan(
    val scale: Float,
    val offsetX: Float,
    val targetScrollYPx: Float,
) {
    /** The caller-facing commit, for code paths that do not need the plan/apply split. */
    fun toCommit(): ZoomCommit = ZoomCommit(scale, targetScrollYPx)
}

/**
 * Awaits every prefetch deferred before a zoom commit. A decode failure is swallowed — its tile
 * falls back to its own spinner/retry path and the commit proceeds — but a [CancellationException]
 * is always rethrown: the awaiting coroutine is being cancelled (e.g. an interrupting gesture
 * cancelled the animation), and swallowing it would let the *cancelled* animation continue past the
 * await into the non-suspending commit calls, leaving a dirty committed layout (U-46).
 */
internal suspend fun List<Deferred<Unit>>.awaitAllCancellable() {
    try {
        awaitAll()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A failed prefetch falls back to the tile's own spinner/retry path.
    }
}

/**
 * Maps an absolute content offset to a `(itemIndex, offsetWithinItem)` scroll target.
 *
 * The mapping runs in the padding-less content coordinate system (U-47): item i starts at
 * `Σ heights before it`, and the landing point of `(i, o)` is `Σ before(i) + o` —
 * `requestScrollToItem(i, o)` scrolls to exactly that and places item i at offset −o; the leading
 * content padding is not part of the scroll coordinate. [contentPaddingPx] only participates in
 * the scrollable-range clamp so a zoom near the strip end never scrolls past the content.
 */
internal fun zoomScrollTarget(
    absoluteOffsetPx: Float,
    itemHeightsPx: List<Float>,
    contentPaddingPx: Float,
    viewportHeightPx: Float,
): Pair<Int, Int> {
    if (itemHeightsPx.isEmpty()) return 0 to 0
    val total = contentPaddingPx * 2f + itemHeightsPx.sum()
    val maxScroll = (total - viewportHeightPx).coerceAtLeast(0f)
    val target = absoluteOffsetPx.coerceIn(0f, maxScroll)
    var cursor = 0f
    itemHeightsPx.forEachIndexed { index, itemHeight ->
        if (target < cursor + itemHeight || index == itemHeightsPx.lastIndex) {
            return index to (target - cursor).roundToInt().coerceAtLeast(0)
        }
        cursor += itemHeight
    }
    return 0 to 0
}

/**
 * The absolute content offset of the list viewport, in the current (committed-scale) layout.
 *
 * `LazyListItemInfo.offset` is a *content-area relative* coordinate (foundation ≥ 1.12, U-47): the
 * leading content padding band is a negative-offset region (`viewportStartOffset =
 * −beforeContentPadding`), so the real scroll position — the content coordinate of the viewport
 * top in the padding-less content space — is the first visible item's content start minus its
 * offset: `scroll = Σ heights before the first visible item − offset`. `requestScrollToItem(i, o)`
 * places item i at offset −o and scrolls to exactly `Σ before(i) + o`, so this function is the
 * exact inverse of [zoomScrollTarget]. The pre-U-47 version added `contentPaddingPx`, which
 * over-reported the scroll by P; through the zoom commit plan that error doubled and landed back
 * shallow by P, netting `+P` on the landing point — the anchored content point visibly jumped up
 * by P on every zoom-in commit while restore cancelled out (which is why only zoom-in jumped).
 * Callers fall back to 0 when the layout info has no visible items yet.
 */
internal fun absoluteScrollOffsetPx(
    firstVisibleIndex: Int,
    firstVisibleOffsetPx: Int,
    itemHeightsPx: List<Float>,
): Float = itemHeightsPx.take(firstVisibleIndex.coerceAtLeast(0)).sum() - firstVisibleOffsetPx

/**
 * The transient window translation that keeps [tap] over the same content point at [relativeScale].
 *
 * The transient transform maps a committed-layout point `p` to `centre + (p - centre) * r + v`. The
 * content point under the tap is expressed as [anchorFromCentre] — its committed-layout position
 * relative to the viewport centre — and requiring `S_r(P) = tap` yields the two formulas below.
 * This is the generalised form of the double-tap anchor: when the animation starts from rest the
 * anchor reduces to the U-43 double-tap case (see [doubleTapWindowTranslation]); when it continues
 * from an interrupted transient the anchor is recovered from that transient, so a re-tap mid
 * animation keeps the new target under the finger at every frame. Pure so tests can assert the
 * anchor invariant directly; clamping to the gesture window happens at the call site.
 */
internal fun zoomWindowTranslation(
    tap: Offset,
    viewport: PageViewport,
    anchorFromCentre: Offset,
    relativeScale: Float,
): Offset = Offset(
    x = (tap.x - viewport.widthPx / 2f) - anchorFromCentre.x * relativeScale,
    y = (tap.y - viewport.heightPx / 2f) - anchorFromCentre.y * relativeScale,
)

/**
 * The transient window translation that keeps [tap] over the same content point at [relativeScale],
 * for a double-tap animation that starts from the committed state.
 *
 * The transient transform maps a committed-layout point `p` to `centre + (p - centre) * r + v`, and
 * the content point under the tap at `r = 1` is `P = (tap.x - committedOffsetXPx, tap.y)`. This is
 * [zoomWindowTranslation] with the anchor recovered from the committed state; at `r = 1` the result
 * is `(committedOffsetXPx, 0)` — exactly the idle tile translation — so an animation starting from
 * rest begins continuous with the committed state; at the final ratio it equals the post-commit
 * visual, so the commit is seamless. Pure so tests can assert the anchor invariant directly;
 * clamping to the gesture window happens at the call site.
 */
internal fun doubleTapWindowTranslation(
    tap: Offset,
    viewport: PageViewport,
    committedOffsetXPx: Float,
    relativeScale: Float,
): Offset {
    val centreX = viewport.widthPx / 2f
    val centreY = viewport.heightPx / 2f
    return zoomWindowTranslation(
        tap = tap,
        viewport = viewport,
        anchorFromCentre = Offset(
            x = tap.x - committedOffsetXPx - centreX,
            y = tap.y - centreY,
        ),
        relativeScale = relativeScale,
    )
}

/**
 * The transient window translation for the U-44 double-tap *restore*: the layout has already been
 * committed to the fitted size (1x) and [relativeScale] `r'` is the absolute ratio of the transient
 * over that new layout, tweening from [oldScale] down to 1.
 *
 * - Horizontal: the pre-commit pan [oldCommittedOffsetXPx] must shrink to 0 in proportion to the
 *   window slack, `v_x(r') = offsetX_old * (r' - 1) / (oldScale - 1)`. At the seed `r' = oldScale`
 *   this reproduces the pre-commit visual pixel for pixel (the committed-layout point under the tap
 *   maps back to its old screen position); at `r' = 1` it is exactly 0 — the identity state — so
 *   clearing the transient is invisible. Because `|offsetX_old| <= w(oldScale - 1) / 2`, the
 *   interpolation satisfies `|v_x(r')| <= w(r' - 1) / 2` at every frame: the translation never
 *   exceeds what the transient scale can cover, so no letterbox bars can appear mid-animation.
 * - Vertical: the tapped content point is anchored by the commit
 *   (`layoutY - targetScroll = tap.y`), so `v_y(r') = (tap.y - centreY) * (1 - r')` keeps it under
 *   the tap at every frame.
 *
 * The horizontal anchor drifts towards its natural width-fitted position as `r' -> 1`; that is
 * expected, since a width-fitted page has no horizontal freedom. Pure so tests can assert the
 * invariants directly; clamping to the gesture window happens at the call site.
 */
internal fun restoreWindowTranslation(
    tap: Offset,
    viewport: PageViewport,
    oldCommittedOffsetXPx: Float,
    oldScale: Float,
    relativeScale: Float,
): Offset {
    val windowX = if (abs(oldScale - 1f) > WINDOW_SCALE_EPSILON) {
        oldCommittedOffsetXPx * (relativeScale - 1f) / (oldScale - 1f)
    } else {
        0f
    }
    return Offset(
        x = windowX,
        y = (tap.y - viewport.heightPx / 2f) * (1f - relativeScale),
    )
}

/** Remembered per page so every page keeps its own pan and zoom. */
@Composable
internal fun rememberReaderZoomState(): ReaderZoomState = remember { ReaderZoomState() }
