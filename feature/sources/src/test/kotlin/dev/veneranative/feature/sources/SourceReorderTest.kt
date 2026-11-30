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

    @Test
    fun `a long press inside a slot grabs that source`() {
        val visible = listOf(
            DragSlot(index = 4, top = 0f, bottom = 100f),
            DragSlot(index = 5, top = 110f, bottom = 210f),
        )
        assertEquals(4, slotAt(0f, visible)?.index)
        assertEquals(4, slotAt(99.9f, visible)?.index)
        assertEquals(5, slotAt(110f, visible)?.index)
    }

    @Test
    fun `a long press in a gap grabs nothing`() {
        val visible = listOf(
            DragSlot(index = 1, top = 0f, bottom = 100f),
            DragSlot(index = 2, top = 110f, bottom = 210f),
        )
        assertNull(slotAt(105f, visible))
        assertNull(slotAt(-1f, visible))
        assertNull(slotAt(900f, visible))
    }

    @Test
    fun `the floating card is centred on the finger and ignores slot movement`() {
        val grabbedCentre = 40f
        val fingerTravel = 120f
        val cardHeight = 96f
        // The overlay top depends only on the grabbed centre and the finger's travel; scrolling
        // may move or dispose the original slot without affecting it.
        assertEquals(112f, draggedTop(grabbedCentre + fingerTravel, cardHeight), 0.0001f)
        // A taller card still centres its middle on the same finger position.
        assertEquals(100f, draggedTop(grabbedCentre + fingerTravel, slotHeight = 120f), 0.0001f)
    }
}
