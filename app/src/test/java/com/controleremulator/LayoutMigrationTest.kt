package com.controleremulator

import com.controleremulator.hid.PadButton
import com.controleremulator.layout.Direction
import com.controleremulator.layout.ElementType
import com.controleremulator.layout.HitShape
import com.controleremulator.layout.LayoutMigration
import com.controleremulator.layout.PadElement
import com.controleremulator.layout.PadLayout
import com.controleremulator.layout.StickSide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LayoutMigrationTest {

    private val eps = 1e-5f

    private fun cluster() = PadElement(
        "face", ElementType.BUTTON_CLUSTER, cx = 0.8f, cy = 0.5f, rx = 0.1f, ry = 0.2f,
        opacity = 0.7f, visible = false,
        directionBindings = mutableMapOf(
            Direction.SOUTH to PadButton.A, Direction.EAST to PadButton.B,
            Direction.WEST to PadButton.X, Direction.NORTH to PadButton.Y,
        ),
    )

    private fun dpad(diagonals: Boolean = true) = PadElement(
        "dpad", ElementType.DPAD_AREA, cx = 0.2f, cy = 0.6f, rx = 0.1f, ry = 0.2f,
        diagonals = diagonals, opacity = 0.4f,
    )

    private fun legacy(vararg e: PadElement) =
        PadLayout("t", "t", 2.0f, mutableListOf(*e), schema = 1)

    @Test
    fun clusterBecomesFourButtonsWhereItWasDrawn() {
        val out = LayoutMigration.splitLegacy(legacy(cluster()))
        assertEquals(2, out.schema)
        assertEquals(4, out.elements.size)
        // base = min(0.1 * 2, 0.2) = 0.2 height units; offset 0.64 * base, radius 0.36 * base.
        val off = 0.2f * 0.64f
        val r = 0.2f * 0.36f
        val north = out.findById("face_north")!!
        assertEquals(0.8f, north.cx, eps)
        assertEquals(0.5f - off, north.cy, eps)
        val east = out.findById("face_east")!!
        assertEquals(0.8f + off / 2f, east.cx, eps)
        assertEquals(0.5f, east.cy, eps)
        for (b in out.elements) {
            assertEquals(ElementType.BUTTON, b.type)
            assertEquals(HitShape.RADIAL, b.shape)
            assertEquals(r, b.ry, eps)
            assertEquals(r / 2f, b.rx, eps)
            assertEquals(1.3f, b.reach, eps)
            assertEquals(PadLayout.GROUP_FACE, b.group)
            assertEquals(0.7f, b.opacity, eps)
            assertEquals(false, b.visible)
        }
        assertEquals(PadButton.Y, north.binding)
        assertEquals(PadButton.A, out.findById("face_south")!!.binding)
        assertEquals(PadButton.B, east.binding)
        assertEquals(PadButton.X, out.findById("face_west")!!.binding)
    }

    @Test
    fun dpadBecomesFourDistinctArmsInTheDpadGroup() {
        val out = LayoutMigration.splitLegacy(legacy(dpad(diagonals = false)))
        assertEquals(4, out.elements.size)
        assertEquals(
            setOf(Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST),
            out.elements.map { it.direction }.toSet(),
        )
        for (a in out.elements) {
            assertEquals(ElementType.DPAD_BUTTON, a.type)
            assertEquals(HitShape.RECT, a.shape)
            assertEquals(PadLayout.GROUP_DPAD, a.group)
            assertEquals(false, a.diagonals)
            assertEquals("dpad_" + a.direction, a.id)
            assertEquals(LayoutMigration.DPAD_ARM_REACH, a.reach, eps)
        }
        // The cross spans its old extent: the outer edge of the north arm is at cy - base.
        val n = out.findById("dpad_north")!!
        assertEquals(0.6f - 0.2f, n.cy - n.ry, eps)
        val e = out.findById("dpad_east")!!
        assertEquals(0.2f + 0.2f / 2f, e.cx + e.rx, eps)
    }

    @Test
    fun otherElementsAreUntouchedAndOrderIsKept() {
        val stick = PadElement("s", ElementType.STICK, 0.3f, 0.5f, 0.1f, 0.2f, side = StickSide.RIGHT)
        val btn = PadElement("b", ElementType.BUTTON, 0.5f, 0.1f, 0.05f, 0.05f, binding = PadButton.L1)
        val out = LayoutMigration.splitLegacy(legacy(stick, cluster(), btn))
        assertEquals(listOf("s", "face_north", "face_east", "face_south", "face_west", "b"), out.elements.map { it.id })
        assertEquals(stick, out.elements[0])
        assertNull(out.elements[0].zone)
        assertEquals(btn, out.elements[5])
    }

    @Test
    fun inputIsNotMutated() {
        val src = legacy(cluster(), dpad())
        LayoutMigration.splitLegacy(src)
        assertEquals(2, src.elements.size)
        assertEquals(1, src.schema)
    }

    @Test
    fun idempotent() {
        val once = LayoutMigration.splitLegacy(legacy(cluster(), dpad()))
        val twice = LayoutMigration.splitLegacy(once)
        assertEquals(once, twice)
        assertEquals(2, twice.schema)
    }

    @Test
    fun aDiagonalCornerOfTheCrossIsInsideBothNeighbouringArms() {
        // The concave corner of the old cross: 0.34 of the base out on both axes (height units).
        val out = LayoutMigration.splitLegacy(legacy(dpad()))
        val base = 0.2f
        for ((vy, hx) in listOf(Direction.NORTH to Direction.EAST, Direction.SOUTH to Direction.WEST)) {
            val px = 0.2f + (if (hx == Direction.EAST) 1 else -1) * 0.34f * base / 2f
            val py = 0.6f + (if (vy == Direction.SOUTH) 1 else -1) * 0.34f * base
            for (dir in listOf(vy, hx)) {
                val a = out.findById("dpad_$dir")!!
                assertTrue(dir, abs(px - a.cx) <= a.rx * a.reach)
                assertTrue(dir, abs(py - a.cy) <= a.ry * a.reach)
            }
        }
    }
}
