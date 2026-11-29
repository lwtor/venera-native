package dev.veneranative.feature.sources

import dev.veneranative.core.model.SourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The drag is a visual displacement until the drop: the data order is untouched while the gesture
 * runs, because reordering mid-drag changes the first visible item's key and LazyList scrolls the
 * whole page to keep that item anchored. These tests pin the two pieces that replace it: settled
 * cards sliding one slot towards the gap, and a single reorder computed from the target index.
 */
class SourceReorderTest {

    private fun order(vararg ids: String) = ids.map(::SourceId)

    @Test
    fun `dragging the first source onto the second moves it one slot down`() {
        assertEquals(
            order("b", "a", "c"),
            sourceIdsAfterDrag(order("a", "b", "c"), SourceId("a"), 1),
        )
    }

    @Test
    fun `dragging down several slots lands on the target index`() {
        assertEquals(
            order("b", "c", "a", "d"),
            sourceIdsAfterDrag(order("a", "b", "c", "d"), SourceId("a"), 2),
        )
    }

    @Test
    fun `dragging up lands on the target index`() {
        assertEquals(
            order("a", "c", "b", "d"),
            sourceIdsAfterDrag(order("a", "b", "c", "d"), SourceId("c"), 1),
        )
    }

    @Test
    fun `dropping at the original index is a no-op`() {
        assertNull(sourceIdsAfterDrag(order("a", "b"), SourceId("a"), 0))
    }

    @Test
    fun `an unknown dragged id is a no-op`() {
        assertNull(sourceIdsAfterDrag(order("a", "b"), SourceId("gone"), 1))
    }

    @Test
    fun `no target means no reorder`() {
        assertNull(sourceIdsAfterDrag(order("a", "b"), SourceId("a"), -1))
    }

    @Test
    fun `a target past the end lands on the last slot`() {
        assertEquals(
            order("b", "c", "a"),
            sourceIdsAfterDrag(order("a", "b", "c"), SourceId("a"), 9),
        )
    }

    @Test
    fun `cards between the origin and the target move up one slot`() {
        assertEquals(-100f, dragShift(1, draggedIndex = 0, targetIndex = 2, slotExtent = 100f), 0f)
        assertEquals(-100f, dragShift(2, draggedIndex = 0, targetIndex = 2, slotExtent = 100f), 0f)
        assertEquals(0f, dragShift(0, draggedIndex = 0, targetIndex = 2, slotExtent = 100f), 0f)
        assertEquals(0f, dragShift(3, draggedIndex = 0, targetIndex = 2, slotExtent = 100f), 0f)
    }

    @Test
    fun `cards between the target and the origin move down one slot`() {
        assertEquals(100f, dragShift(1, draggedIndex = 3, targetIndex = 1, slotExtent = 100f), 0f)
        assertEquals(100f, dragShift(2, draggedIndex = 3, targetIndex = 1, slotExtent = 100f), 0f)
        assertEquals(0f, dragShift(3, draggedIndex = 3, targetIndex = 1, slotExtent = 100f), 0f)
        assertEquals(0f, dragShift(0, draggedIndex = 3, targetIndex = 1, slotExtent = 100f), 0f)
    }

    @Test
    fun `no drag means no shift`() {
        assertEquals(0f, dragShift(1, draggedIndex = -1, targetIndex = -1, slotExtent = 100f), 0f)
        assertEquals(0f, dragShift(1, draggedIndex = 0, targetIndex = 0, slotExtent = 100f), 0f)
    }

    @Test
    fun `the slot under the finger is the target`() {
        val visible = listOf(
            DragSlot(index = 4, top = 0f, bottom = 100f),
            DragSlot(index = 5, top = 100f, bottom = 200f),
            DragSlot(index = 6, top = 200f, bottom = 300f),
        )
        assertEquals(4, targetIndexAt(50f, visible))
        assertEquals(5, targetIndexAt(150f, visible))
        assertEquals(6, targetIndexAt(250f, visible))
    }

    @Test
    fun `a finger in the gap picks the nearest slot`() {
        val visible = listOf(
            DragSlot(index = 1, top = 0f, bottom = 100f),
            DragSlot(index = 2, top = 110f, bottom = 210f),
        )
        assertEquals(1, targetIndexAt(104f, visible))
        assertEquals(2, targetIndexAt(106f, visible))
    }

    @Test
    fun `a finger beyond the visible slots stays on the nearest edge slot`() {
        val visible = listOf(
            DragSlot(index = 4, top = 200f, bottom = 300f),
            DragSlot(index = 5, top = 300f, bottom = 400f),
        )
        assertEquals(4, targetIndexAt(-40f, visible))
        assertEquals(5, targetIndexAt(900f, visible))
    }

    @Test
    fun `no visible source slots has no target`() {
        assertNull(targetIndexAt(50f, emptyList()))
    }

    private fun assertVisualCentre(initialCentre: Float, dragDelta: Float, layoutCentre: Float) {
        val visual = layoutCentre + draggedTranslation(initialCentre, dragDelta, layoutCentre)
        assertEquals(initialCentre + dragDelta, visual, 0.0001f)
    }

    @Test
    fun `translation follows the finger's cumulative travel`() {
        // Same layout slot, finger travels 120px: the whole travel becomes translation.
        assertEquals(120f, draggedTranslation(40f, 120f, 40f), 0.0001f)
        assertVisualCentre(40f, 120f, 40f)
    }

    @Test
    fun `an edge scroll that moves the layout centre does not shift the card under the finger`() {
        val initialCentre = 40f
        val dragDelta = 120f
        // The list scrolls, so the dragged card's slot centre moves from 40 to 130.
        val before = draggedTranslation(initialCentre, dragDelta, 40f)
        val after = draggedTranslation(initialCentre, dragDelta, 130f)
        assertVisualCentre(initialCentre, dragDelta, 40f)
        assertVisualCentre(initialCentre, dragDelta, 130f)
        // The translation absorbs exactly the slot shift, so the card never jumps.
        assertEquals(before - 90f, after, 0.0001f)
    }
}
