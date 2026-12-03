package dev.veneranative.feature.reader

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
 * horizontal pan (tiles are decoded at the full zoomed width, so horizontal panning never blanks).
 *
 * While a pinch is active a transient transform ([gestureScale] / [gestureOffsetX] / [gestureOffsetY])
 * gives smooth finger-following feedback on top of the committed layout; when the gesture ends it is
 * committed back into [scale] / [offsetX] and the list is re-anchored so the content point under the
 * finger stays put.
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

    /** True while a pinch transform is active and has not been committed. */
    val isGesturing: Boolean
        get() = abs(gestureScale - scale) > SCALE_EPSILON ||
            abs(gestureOffsetX - offsetX) > 0.5f ||
            abs(gestureOffsetY) > 0.5f

    /** graphicsLayer scale multiplier over the committed layout (1 when idle). */
    val renderScale: Float get() = gestureScale / scale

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

    private fun resolveCommit(
        newScale: Float,
        relativeScale: Float,
        translationX: Float,
        translationY: Float,
        anchor: Offset,
        viewport: PageViewport,
        scrollYPx: Float,
    ): ZoomCommit {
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
        scale = newScale
        offsetX = newOffsetX
        gestureScale = newScale
        gestureOffsetX = newOffsetX
        gestureOffsetY = 0f
        return ZoomCommit(newScale, targetScrollYPx)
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

/** Remembered per page so every page keeps its own pan and zoom. */
@Composable
internal fun rememberReaderZoomState(): ReaderZoomState = remember { ReaderZoomState() }