package dev.veneranative.feature.reader

/**
 * Long-press hotspot for the reader, expressed as viewport fractions.
 *
 * The control panel owns the central 90% of the page so it can be summoned without hunting for a
 * small spot. It is the only hotspot: while the toolbar is hidden a long press anywhere in here
 * means "show the toolbar", and the middle of the screen is never a surprise second action. The
 * per-page split sheet is reached by long-pressing a page while the toolbar is already up.
 */
internal object ReaderControlsTapTarget {
    private const val CONTROL_HORIZONTAL_START = 0.05f
    private const val CONTROL_HORIZONTAL_END = 0.95f
    private const val CONTROL_VERTICAL_START = 0.05f
    private const val CONTROL_VERTICAL_END = 0.95f

    /** Central 90% of the page: long press here toggles the control panel. */
    fun contains(xPx: Float, yPx: Float, widthPx: Float, heightPx: Float): Boolean =
        within(xPx, yPx, widthPx, heightPx, CONTROL_HORIZONTAL_START, CONTROL_HORIZONTAL_END, CONTROL_VERTICAL_START, CONTROL_VERTICAL_END)

    private fun within(
        xPx: Float,
        yPx: Float,
        widthPx: Float,
        heightPx: Float,
        horizontalStart: Float,
        horizontalEnd: Float,
        verticalStart: Float,
        verticalEnd: Float,
    ): Boolean {
        if (widthPx <= 0f || heightPx <= 0f) return false
        val xFraction = xPx / widthPx
        val yFraction = yPx / heightPx
        return xFraction in horizontalStart..horizontalEnd && yFraction in verticalStart..verticalEnd
    }
}
