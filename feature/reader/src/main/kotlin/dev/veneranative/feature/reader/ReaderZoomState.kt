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
 * ([animateToggleZoom]) and commits it at the end of the animation.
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
     * Commits the transient pinch into layout. Returns the new scale and the absolute scroll offset
     * (in the new layout) that keeps [anchor] — the gesture centroid — over the same content point,
     * or null when the scale did not change and only the horizontal pan needs applying.
     */
    fun commitGesture(
        anchor: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
    ): ZoomCommit? {
        val newScale = gestureScale
        if (abs(newScale - scale) <= SCALE_EPSILON) {
            offsetX = gestureOffsetX.coerceIn(horizontalLimit(viewport, scale))
            gestureScale = scale
            gestureOffsetX = offsetX
            gestureOffsetY = 0f
            return null
        }
        return resolveCommit(
            newScale = newScale,
            relativeScale = gestureScale / scale,
            translationX = gestureOffsetX,
            translationY = gestureOffsetY,
            anchor = anchor,
            viewport = viewport,
            scrollYPx = scrollYPx,
        )
    }

    /** Toggles between fitted size and 2x zoom, keeping the tapped point under the finger. */
    fun toggleZoomAt(
        tap: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
    ): ZoomCommit? {
        val newScale = if (isZoomed) MIN_SCALE else DOUBLE_TAP_SCALE
        return resolveCommit(
            newScale = newScale,
            relativeScale = 1f,
            translationX = offsetX,
            translationY = 0f,
            anchor = tap,
            viewport = viewport,
            scrollYPx = scrollYPx,
        )
    }

    /**
     * Animates the double-tap zoom as a transient transform, then commits it to layout.
     *
     * The commit target is computed up front without touching state; the transient
     * [renderScale] tweens from the current ratio toward the target ratio while the temporary
     * offsets follow [doubleTapWindowTranslation], which keeps the tapped content point under the
     * tap at every frame. At the final ratio the transient values equal the post-commit visual, so
     * committing and re-anchoring the scroll is seamless. If the coroutine is cancelled
     * mid-animation the transient values stay as they are: a following gesture continues from them
     * instead of snapping back to the committed state.
     */
    suspend fun animateToggleZoom(
        tap: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
        contentLayoutHeightPx: Float,
        onCommit: (ZoomCommit) -> Unit,
    ) {
        val newScale = if (isZoomed) MIN_SCALE else DOUBLE_TAP_SCALE
        // Anchored against the *current* visual: from rest the transient equals the committed
        // state (identical inputs to [toggleZoomAt]); a re-tap mid-animation anchors against the
        // transient visual it interrupted, so the new target stays under the finger.
        val resolved = computeCommit(
            newScale = newScale,
            relativeScale = gestureScale / scale,
            translationX = gestureOffsetX,
            translationY = gestureOffsetY,
            anchor = tap,
            viewport = viewport,
            scrollYPx = scrollYPx,
        )
        // Starting from the current transient ratio lets a re-tap mid-animation continue smoothly;
        // from rest the ratio is 1 and the first frame equals the idle state.
        val ratio = Animatable(gestureScale / scale)
        ratio.animateTo(
            targetValue = resolved.scale / scale,
            animationSpec = tween(DOUBLE_TAP_ANIMATION_MILLIS, easing = FastOutSlowInEasing),
        ) {
            val frame = value
            gestureScale = (scale * frame).coerceIn(MIN_SCALE, MAX_SCALE)
            val window = doubleTapWindowTranslation(
                tap = tap,
                viewport = viewport,
                committedOffsetXPx = offsetX,
                relativeScale = frame,
            )
            gestureOffsetX = window.x.coerceIn(horizontalLimit(viewport, gestureScale))
            val visualHeight = contentLayoutHeightPx * (gestureScale / scale)
            val limitY = ((visualHeight - viewport.heightPx) / 2f).coerceAtLeast(0f)
            gestureOffsetY = window.y.coerceIn(-limitY, limitY)
        }
        applyCommit(resolved)
        onCommit(ZoomCommit(resolved.scale, resolved.targetScrollYPx))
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

    /** A fully resolved zoom commit: the new layout state plus the caller-facing scroll target. */
    private data class ResolvedCommit(
        val scale: Float,
        val offsetX: Float,
        val targetScrollYPx: Float,
    )

    private fun computeCommit(
        newScale: Float,
        relativeScale: Float,
        translationX: Float,
        translationY: Float,
        anchor: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
    ): ResolvedCommit {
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
        return ResolvedCommit(newScale, newOffsetX, targetScrollYPx)
    }

    private fun applyCommit(resolved: ResolvedCommit) {
        scale = resolved.scale
        offsetX = resolved.offsetX
        gestureScale = resolved.scale
        gestureOffsetX = resolved.offsetX
        gestureOffsetY = 0f
    }

    private fun resolveCommit(
        newScale: Float,
        relativeScale: Float,
        translationX: Float,
        translationY: Float,
        anchor: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
    ): ZoomCommit {
        val resolved = computeCommit(
            newScale = newScale,
            relativeScale = relativeScale,
            translationX = translationX,
            translationY = translationY,
            anchor = anchor,
            viewport = viewport,
            scrollYPx = scrollYPx,
        )
        applyCommit(resolved)
        return ZoomCommit(resolved.scale, resolved.targetScrollYPx)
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
 * Maps an absolute content offset to a `(itemIndex, offsetWithinItem)` scroll target.
 *
 * [itemHeightsPx] are the full laid-out heights of each item (tile height plus its spacing);
 * [contentPaddingPx] is the padding before the first item. The offset is clamped to the scrollable
 * range so a zoom near the strip end never scrolls past the content.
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
    var cursor = contentPaddingPx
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
 * `LazyListLayoutInfo.visibleItemsInfo.first().offset` is the first visible item's position relative
 * to the viewport top, so negating it (the pre-U-43 mistake) loses every item height above the first
 * visible item and makes a deep-scroll zoom anchor collapse to the strip start. The real content
 * coordinate of the viewport top is the first visible item's content start — content padding plus
 * the heights of all items before it — minus that item's offset. Callers fall back to 0 when the
 * layout info has no visible items yet.
 */
internal fun absoluteScrollOffsetPx(
    firstVisibleIndex: Int,
    firstVisibleOffsetPx: Int,
    itemHeightsPx: List<Float>,
    contentPaddingPx: Float,
): Float = contentPaddingPx +
    itemHeightsPx.take(firstVisibleIndex.coerceAtLeast(0)).sum() -
    firstVisibleOffsetPx

/**
 * The transient window translation that keeps [tap] over the same content point at [relativeScale].
 *
 * The transient transform maps a committed-layout point `p` to `centre + (p - centre) * r + v`, and
 * the content point under the tap at `r = 1` is `P = (tap.x - committedOffsetXPx, tap.y)`. Requiring
 * `S_r(P) + v = tap` yields the two formulas below. At `r = 1` the result is
 * `(committedOffsetXPx, 0)` — exactly the idle tile translation — so an animation starting from rest
 * begins continuous with the committed state; at the final ratio it equals the post-commit visual,
 * so the commit is seamless. Pure so tests can assert the anchor invariant directly; clamping to
 * the gesture window happens at the call site.
 */
internal fun doubleTapWindowTranslation(
    tap: Offset,
    viewport: PageViewport,
    committedOffsetXPx: Float,
    relativeScale: Float,
): Offset {
    val centreX = viewport.widthPx / 2f
    val centreY = viewport.heightPx / 2f
    val planeX = tap.x - committedOffsetXPx
    return Offset(
        x = tap.x - centreX - (planeX - centreX) * relativeScale,
        y = (tap.y - centreY) * (1f - relativeScale),
    )
}

/** Remembered per page so every page keeps its own pan and zoom. */
@Composable
internal fun rememberReaderZoomState(): ReaderZoomState = remember { ReaderZoomState() }
