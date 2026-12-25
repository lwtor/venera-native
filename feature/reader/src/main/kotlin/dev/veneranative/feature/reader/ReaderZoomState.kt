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
 * ([animateToggleZoom]). When zooming out, the fitted layout is applied before drawing a smaller
 * frame so the clipped list layer still covers the viewport.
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
        // Only the laid-out viewport is guaranteed to be drawn by the lazy list.
        val drawnHeight = minOf(contentLayoutHeightPx, viewport.heightPx.toFloat()) * renderScale
        val limitY = ((drawnHeight - viewport.heightPx) / 2f).coerceAtLeast(0f)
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
        resolveY: ((Float, Float, Float) -> ZoomVerticalLanding)? = null,
    ): ZoomCommitPlan? {
        if (abs(gestureScale - scale) <= SCALE_EPSILON) return null
        return planLanding(gestureScale, anchor, viewport, scrollYPx, resolveY).plan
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

    /** Animates between the current visual and the actual landing position of the new layout. */
    internal suspend fun animateToggleZoom(
        tap: Offset,
        viewport: PageViewport,
        readViewport: () -> ZoomViewport,
        preScroll: (ZoomCommitPlan) -> Unit = {},
        prefetch: (ZoomCommitPlan) -> List<Deferred<Unit>> = { emptyList() },
        resolveY: ((Float, Float, Float) -> ZoomVerticalLanding)? = null,
    ) {
        val targetScale = if (isZoomed) MIN_SCALE else DOUBLE_TAP_SCALE
        val centreY = viewport.heightPx / 2f
        val rebasing = targetScale < scale
        var plannedViewport = readViewport()
        var landing = planLanding(targetScale, tap, viewport, plannedViewport.scrollY, resolveY)
        var jobs = prefetch(landing.plan)
        var refreshed = false
        // Where the tapped content actually sits once the tween ends. endY is derived from the
        // initial landing, so a refreshed landing must be corrected from this baseline — not from
        // tap.y, which differs whenever the list clamped the previous landing (U-54).
        var displayedScreenY = landing.screenY

        suspend fun prepareLanding() {
            while (true) {
                val current = readViewport()
                if (current != plannedViewport) {
                    // Page discovery can change both the scroll limit and the visible tile set.
                    jobs.forEach { it.cancel() }
                    plannedViewport = current
                    landing = planLanding(targetScale, tap, viewport, current.scrollY, resolveY)
                    jobs = prefetch(landing.plan)
                    refreshed = true
                }
                jobs.awaitAllCancellable()
                if (readViewport() != plannedViewport) continue
                if (refreshed && !rebasing) {
                    // At the new scroll limit the visible point may no longer land under the tap.
                    // Ease from where the content actually is to the reachable edge before the
                    // layout exchange. Subtracting tap.y here leaves a residual jump whenever the
                    // previous landing was itself clamped, and accumulates across refreshes (U-54).
                    val correction = landing.screenY - displayedScreenY
                    if (abs(correction) > 1f) {
                        Animatable(gestureOffsetY).animateTo(
                            targetValue = gestureOffsetY + correction,
                            animationSpec = tween(LANDING_ADJUSTMENT_MILLIS, easing = FastOutSlowInEasing),
                        ) { gestureOffsetY = value }
                    }
                    displayedScreenY = landing.screenY
                    if (readViewport() != plannedViewport) continue
                }
                return
            }
        }

        if (rebasing) {
            prepareLanding()
            val seedY = tap.y - centreY - (landing.screenY - centreY) * (gestureScale / targetScale)
            preScroll(landing.plan)
            rebaseGesture(landing.plan, seedY)
        }
        val startScale = gestureScale
        val startX = gestureOffsetX
        val startY = gestureOffsetY
        val endX = landing.plan.offsetX
        val endY = if (rebasing) 0f else {
            landing.screenY - centreY - (layoutYAt(tap.y, centreY) - centreY) * (targetScale / scale)
        }
        Animatable(0f).animateTo(
            targetValue = 1f,
            animationSpec = tween(DOUBLE_TAP_ANIMATION_MILLIS, easing = FastOutSlowInEasing),
        ) {
            gestureScale = startScale + (targetScale - startScale) * value
            gestureOffsetX = startX + (endX - startX) * value
            gestureOffsetY = startY + (endY - startY) * value
        }
        if (!rebasing) {
            prepareLanding()
            preScroll(landing.plan)
        }
        applyCommit(landing.plan)
    }

    internal fun planLanding(
        newScale: Float,
        anchor: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
        resolveY: ((Float, Float, Float) -> ZoomVerticalLanding)?,
    ): ZoomLanding {
        val plan = computeCommit(
            newScale, renderScale, gestureOffsetX, gestureOffsetY, anchor, viewport, scrollYPx,
        )
        val contentY = scrollYPx + layoutYAt(anchor.y, viewport.heightPx / 2f)
        val vertical = resolveY?.invoke(newScale, contentY, anchor.y)
            ?: ZoomVerticalLanding(plan.targetScrollYPx, anchor.y)
        return ZoomLanding(plan.copy(targetScrollYPx = vertical.scrollY), vertical.screenY)
    }

    private fun layoutYAt(screenY: Float, centreY: Float): Float =
        (screenY - centreY - gestureOffsetY) / renderScale + centreY

    /** Changes the layout underneath the current zoom without shrinking the clipped list layer. */
    internal fun rebaseGesture(plan: ZoomCommitPlan, translationY: Float) {
        scale = plan.scale
        offsetX = plan.offsetX
        gestureOffsetY = translationY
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

        private const val LANDING_ADJUSTMENT_MILLIS = 100
        private const val TILE_TRANSLATION_EPSILON = 0.01f
    }
}

/** Result of committing a zoom: the new layout scale and the scroll offset that preserves the anchor. */
data class ZoomCommit(val scale: Float, val targetScrollYPx: Float)

/** Scroll and tile-layout identity used to validate a landing across suspension. */
internal data class ZoomViewport(val scrollY: Float, val layoutRevision: Any? = null)

internal data class ZoomVerticalLanding(val scrollY: Float, val screenY: Float)

internal data class ZoomLanding(val plan: ZoomCommitPlan, val screenY: Float)

/**
 * Measured zoom geometry. The source point is relative to a page's image, independent of how
 * many tiles the decoder uses at either scale. Page and list padding have their own coordinates.
 */
internal class ZoomStrip(
    val itemHeights: List<Float>,
    private val imageHeights: List<Float>,
    val contentPaddingPx: Float,
    private val pagePaddingPx: Float,
) {
    val height = itemHeights.sum() + 2 * contentPaddingPx

    fun mapScreenContentY(contentY: Float, target: ZoomStrip): Float {
        var sourceTop = contentPaddingPx
        var targetTop = target.contentPaddingPx
        for (index in imageHeights.indices) {
            val imageHeight = imageHeights[index]
            val targetHeight = target.imageHeights[index]
            val imageTop = sourceTop + pagePaddingPx
            val imageBottom = imageTop + imageHeight
            val targetImageTop = targetTop + target.pagePaddingPx
            if (contentY <= imageTop) return targetImageTop + (contentY - imageTop)
            if (contentY <= imageBottom) {
                return targetImageTop + (contentY - imageTop) / imageHeight * targetHeight
            }
            sourceTop = imageBottom + pagePaddingPx
            targetTop = targetImageTop + targetHeight + target.pagePaddingPx
        }
        return targetTop + (contentY - sourceTop)
    }

    fun resolveLanding(mappedContentY: Float, anchorY: Float, viewportHeight: Float): ZoomVerticalLanding {
        val scrollY = (mappedContentY - anchorY)
            .coerceIn(0f, (height - viewportHeight).coerceAtLeast(0f))
            .roundToInt()
            .toFloat()
        return ZoomVerticalLanding(scrollY, mappedContentY - scrollY)
    }
}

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
 * Scroll target that places the boundary between an auto-prepended previous chapter and the
 * current one at the middle of the viewport: the bottom of the previous chapter's last page sits
 * above the boundary and the current chapter starts below it. Returns null when there is no item
 * belonging to the previous chapter.
 */
internal fun previousChapterBoundaryScroll(
    currentChapterStartItem: Int,
    itemHeightsPx: List<Float>,
    contentPaddingPx: Float,
    viewportHeightPx: Float,
): Pair<Int, Int>? {
    val lastPreviousItem = currentChapterStartItem - 1
    if (lastPreviousItem !in itemHeightsPx.indices) return null
    val boundaryY = itemHeightsPx.take(lastPreviousItem + 1).sum() - viewportHeightPx / 2f
    return zoomScrollTarget(boundaryY, itemHeightsPx, contentPaddingPx, viewportHeightPx)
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

/** Remembered per page so every page keeps its own pan and zoom. */
@Composable
internal fun rememberReaderZoomState(): ReaderZoomState = remember { ReaderZoomState() }
