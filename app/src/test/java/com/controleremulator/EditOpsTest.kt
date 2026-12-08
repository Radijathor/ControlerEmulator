package com.controleremulator

import com.controleremulator.editor.EditOps
import com.controleremulator.editor.EditOps.Corner
import com.controleremulator.layout.ElementType
import com.controleremulator.layout.PadElement
import com.controleremulator.layout.Zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditOpsTest {

    private fun el(cx: Float, cy: Float, rx: Float, ry: Float) =
        PadElement(id = "e", type = ElementType.BUTTON, cx = cx, cy = cy, rx = rx, ry = ry)

    private fun group() = listOf(
        el(0.30f, 0.60f, 0.04f, 0.08f),
        el(0.40f, 0.60f, 0.04f, 0.08f),
        el(0.35f, 0.50f, 0.04f, 0.08f),
        el(0.35f, 0.70f, 0.04f, 0.08f),
    )

    @Test
    fun percentMapsToSizeAndBack() {
        val e = el(0.5f, 0.5f, 0.10f, 0.10f)
        val ref = el(0.5f, 0.5f, 0.06f, 0.08f)
        EditOps.setSizePercent(e, ref.ry, 1.5f)
        assertEquals(0.12f, e.ry, 1e-5f)
        assertEquals(1.5f, EditOps.percentOf(e, ref), 1e-5f)
    }

    @Test
    fun percentIsClampedToRange() {
        val e = el(0.5f, 0.5f, 0.1f, 0.1f)
        EditOps.setSizePercent(e, 0.1f, 9f)
        assertEquals(0.1f * EditOps.MAX_PERCENT, e.ry, 1e-5f)
        EditOps.setSizePercent(e, 0.1f, 0.01f)
        assertEquals(0.1f * EditOps.MIN_PERCENT, e.ry, 1e-5f)
    }

    @Test
    fun ratioIsKeptBySetAndStep() {
        val e = el(0.5f, 0.5f, 0.15f, 0.05f)
        EditOps.setSizePercent(e, 0.05f, 1.8f)
        assertEquals(3f, e.rx / e.ry, 1e-4f)
        EditOps.stepScale(e, EditOps.STEP)
        assertEquals(3f, e.rx / e.ry, 1e-4f)
        EditOps.stepScale(e, 1f / EditOps.STEP)
        assertEquals(0.05f * 1.8f, e.ry, 1e-5f)
    }

    @Test
    fun stepRespectsRyLimitsKeepingRatio() {
        val e = el(0.5f, 0.5f, 0.08f, 0.39f)
        EditOps.stepScale(e, 1.1f)
        assertEquals(EditOps.MAX_RY, e.ry, 1e-6f)
        assertEquals(0.08f / 0.39f, e.rx / e.ry, 1e-4f)
    }

    @Test
    fun groupScaleKeepsRelativePositionsAndScalesSpacing() {
        val g = group()
        assertTrue(EditOps.stepScaleGroup(g, 1.1f))
        // The centre (0.35, 0.60) does not move.
        assertEquals(0.35f, g.sumOf { it.cx.toDouble() }.toFloat() / 4, 1e-5f)
        assertEquals(0.60f, g.sumOf { it.cy.toDouble() }.toFloat() / 4, 1e-5f)
        assertEquals(0.35f - 0.05f * 1.1f, g[0].cx, 1e-5f)
        assertEquals(0.35f + 0.05f * 1.1f, g[1].cx, 1e-5f)
        assertEquals(0.60f - 0.10f * 1.1f, g[2].cy, 1e-5f)
        assertEquals(0.08f * 1.1f, g[0].ry, 1e-5f)
        assertEquals(0.04f * 1.1f, g[0].rx, 1e-5f)
    }

    @Test
    fun groupStepPastAClampIsRefusedAndLeavesTheGroupUnchanged() {
        val g = listOf(el(0.3f, 0.5f, 0.05f, 0.30f), el(0.4f, 0.5f, 0.05f, 0.30f))
        val before = g.map { it.copy() }
        assertTrue(EditOps.stepScaleGroup(g, 1.1f)) // 0.33: fine
        assertFalse(EditOps.stepScaleGroup(g, 1.3f)) // 0.429 > 0.40
        // Only the first, accepted step changed anything.
        assertEquals(before[0].ry * 1.1f, g[0].ry, 1e-5f)

        val h = listOf(el(0.02f, 0.5f, 0.02f, 0.05f), el(0.30f, 0.5f, 0.02f, 0.05f))
        val hBefore = h.map { it.copy() }
        assertFalse(EditOps.stepScaleGroup(h, 1.5f)) // left member would go below 0
        assertEquals(hBefore, h)
        val tiny = listOf(el(0.3f, 0.5f, 0.02f, 0.031f), el(0.4f, 0.5f, 0.02f, 0.031f))
        val tBefore = tiny.map { it.copy() }
        assertFalse(EditOps.stepScaleGroup(tiny, 1f / 1.1f)) // ry 0.0282 < 0.03
        assertEquals(tBefore, tiny)
    }

    @Test
    fun groupScaleFromStartIsNotCumulative() {
        val starts = group().map { it.copy() }
        val live = group()
        assertTrue(EditOps.scaleGroupFrom(starts, live, 1.2f))
        assertTrue(EditOps.scaleGroupFrom(starts, live, 1.2f))
        assertEquals(0.08f * 1.2f, live[0].ry, 1e-5f)
    }

    @Test
    fun clampShiftKeepsTheWholeGroupOnScreen() {
        val xs = listOf(0.1f, 0.3f)
        assertEquals(-0.1f, EditOps.clampShift(xs, -0.5f), 1e-6f)
        assertEquals(0.7f, EditOps.clampShift(xs, 0.9f), 1e-6f)
        assertEquals(0.2f, EditOps.clampShift(xs, 0.2f), 1e-6f)
    }

    @Test
    fun zoneCornerDragMovesOnlyThatCorner() {
        val z = EditOps.resizeZone(Zone(0.2f, 0.2f, 0.8f, 0.8f), Corner.TOP_LEFT, 0.1f, 0.3f)
        assertEquals(Zone(0.1f, 0.3f, 0.8f, 0.8f), z)
        val z2 = EditOps.resizeZone(Zone(0.2f, 0.2f, 0.8f, 0.8f), Corner.BOTTOM_RIGHT, 0.9f, 0.7f)
        assertEquals(Zone(0.2f, 0.2f, 0.9f, 0.7f), z2)
    }

    @Test
    fun zoneCornerDragClampsToUnitSquare() {
        val z = EditOps.resizeZone(Zone(0.2f, 0.2f, 0.8f, 0.8f), Corner.TOP_LEFT, -0.5f, -2f)
        assertEquals(0f, z.left, 0f)
        assertEquals(0f, z.top, 0f)
        val z2 = EditOps.resizeZone(Zone(0.2f, 0.2f, 0.8f, 0.8f), Corner.BOTTOM_RIGHT, 3f, 3f)
        assertEquals(1f, z2.right, 0f)
        assertEquals(1f, z2.bottom, 0f)
    }

    @Test
    fun zoneKeepsMinimumSize() {
        val z = EditOps.resizeZone(Zone(0.2f, 0.2f, 0.5f, 0.5f), Corner.BOTTOM_RIGHT, 0.21f, 0.2f)
        assertEquals(0.1f, z.right - z.left, 1e-6f)
        assertEquals(0.1f, z.bottom - z.top, 1e-6f)
    }

    @Test
    fun draggingACornerPastTheOppositeOneDoesNotInvertTheZone() {
        val z = EditOps.resizeZone(Zone(0.2f, 0.2f, 0.5f, 0.5f), Corner.TOP_LEFT, 0.9f, 0.9f)
        assertTrue(z.left < z.right)
        assertTrue(z.top < z.bottom)
        assertEquals(0.4f, z.left, 1e-6f)
        assertEquals(0.5f, z.right, 0f)
        val z2 = EditOps.resizeZone(Zone(0.5f, 0.5f, 0.8f, 0.8f), Corner.BOTTOM_RIGHT, 0f, 0f)
        assertEquals(0.6f, z2.right, 1e-6f)
        assertEquals(0.5f, z2.left, 0f)
    }

    @Test
    fun moveZoneShiftsByTheDeltaAndKeepsItsSize() {
        val z = EditOps.moveZone(Zone(0.2f, 0.3f, 0.5f, 0.7f), 0.1f, -0.1f)
        assertEquals(0.3f, z.left, 1e-6f)
        assertEquals(0.6f, z.right, 1e-6f)
        assertEquals(0.2f, z.top, 1e-6f)
        assertEquals(0.6f, z.bottom, 1e-6f)
    }

    @Test
    fun moveZoneClampsAtAllFourEdgesWithoutShrinking() {
        val start = Zone(0.2f, 0.3f, 0.5f, 0.7f)
        val left = EditOps.moveZone(start, -5f, 0f)
        assertEquals(0f, left.left, 0f)
        assertEquals(0.3f, left.right, 1e-6f)
        val right = EditOps.moveZone(start, 5f, 0f)
        assertEquals(1f, right.right, 1e-6f)
        assertEquals(0.7f, right.left, 1e-6f)
        val up = EditOps.moveZone(start, 0f, -5f)
        assertEquals(0f, up.top, 0f)
        assertEquals(0.4f, up.bottom, 1e-6f)
        val down = EditOps.moveZone(start, 0f, 5f)
        assertEquals(1f, down.bottom, 1e-6f)
        assertEquals(0.6f, down.top, 1e-6f)
    }
}
