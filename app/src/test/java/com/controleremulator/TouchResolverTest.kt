package com.controleremulator

import com.controleremulator.hid.PadButton
import com.controleremulator.layout.Direction
import com.controleremulator.layout.ElementType
import com.controleremulator.layout.HitShape
import com.controleremulator.layout.LayoutMigration
import com.controleremulator.layout.PadElement
import com.controleremulator.layout.PadLayout
import com.controleremulator.layout.StickOriginMode
import com.controleremulator.layout.StickSide
import com.controleremulator.layout.Zone
import com.controleremulator.pad.TouchResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchResolverTest {

    /** A 2000 x 1000 px safe rect at aspect 2.0, so 1 height unit = 1000 px on both axes. */
    private class Rig(val layout: PadLayout) {
        val w = 2000f
        val h = 1000f
        val r = TouchResolver()

        init {
            r.resize(layout.elements.size)
            val groups = layout.elements.map { it.group }
            for ((i, e) in layout.elements.withIndex()) {
                val zone = if (e.type == ElementType.STICK) e.effectiveZone() else null
                r.set(
                    i,
                    when (e.type) {
                        ElementType.STICK -> TouchResolver.KIND_STICK
                        ElementType.DPAD_BUTTON -> TouchResolver.KIND_DPAD
                        else -> TouchResolver.KIND_BUTTON
                    },
                    e.shape == HitShape.RADIAL,
                    px(e.cx), py(e.cy),
                    e.rx * w * e.reach, e.ry * h * e.reach,
                    group = if (e.group == null) -1 else groups.indexOf(e.group),
                    direction = when (e.direction) {
                        Direction.NORTH -> TouchResolver.DIR_N
                        Direction.SOUTH -> TouchResolver.DIR_S
                        Direction.EAST -> TouchResolver.DIR_E
                        Direction.WEST -> TouchResolver.DIR_W
                        else -> 0
                    },
                    diagonals = e.diagonals,
                    summonable = e.type == ElementType.STICK && e.originMode != StickOriginMode.FIXED,
                    zoneLeft = (zone?.left ?: 0f) * w, zoneTop = (zone?.top ?: 0f) * h,
                    zoneRight = (zone?.right ?: 0f) * w, zoneBottom = (zone?.bottom ?: 0f) * h,
                )
            }
        }

        fun px(nx: Float) = nx * w
        fun py(ny: Float) = ny * h
        fun idx(id: String) = layout.elements.indexOfFirst { it.id == id }
        fun el(id: String) = layout.findById(id)!!

        fun down(pid: Int, id: String) = r.down(pid, px(el(id).cx), py(el(id).cy))
        fun down(pid: Int, nx: Float, ny: Float) = r.down(pid, px(nx), py(ny))

        /** Pressed arm directions as a set of Direction strings. */
        fun pressed(): Set<String> = layout.elements.withIndex()
            .filter { it.value.type == ElementType.DPAD_BUTTON && r.isPressed(it.index) }
            .map { it.value.direction!! }.toSet()
    }

    private fun face() = PadElement(
        "face", ElementType.BUTTON_CLUSTER, cx = 0.8f, cy = 0.5f, rx = 0.1f, ry = 0.2f,
        directionBindings = mutableMapOf(
            Direction.SOUTH to PadButton.A, Direction.EAST to PadButton.B,
            Direction.WEST to PadButton.X, Direction.NORTH to PadButton.Y,
        ),
    )

    private fun dpad(diagonals: Boolean = true) = PadElement(
        "dpad", ElementType.DPAD_AREA, cx = 0.2f, cy = 0.6f, rx = 0.1f, ry = 0.2f, diagonals = diagonals,
    )

    private fun stick(id: String, side: StickSide, cx: Float, cy: Float, mode: StickOriginMode) = PadElement(
        id, ElementType.STICK, cx = cx, cy = cy, rx = 0.08f, ry = 0.16f, reach = 1.5f,
        side = side, originMode = mode, clickBinding = PadButton.THUMB_L,
    )

    private fun rig(vararg e: PadElement) =
        Rig(LayoutMigration.splitLegacy(PadLayout("t", "t", 2.0f, mutableListOf(*e))))

    // The d-pad in rig(): centre (0.2, 0.6); base = 0.2 height units = 200 px.
    private val dpadBase = 200f

    // ---- buttons ----------------------------------------------------------

    @Test
    fun touchingTheCentreOfAButtonClaimsIt() {
        val g = rig(face())
        assertEquals(g.idx("face_south"), g.down(0, "face_south"))
        assertTrue(g.r.isOwned(g.idx("face_south")))
        assertFalse(g.r.isOwned(g.idx("face_east")))
    }

    @Test
    fun slidingFromOneButtonToAnotherMovesTheClaim() {
        val g = rig(face())
        g.down(0, "face_south")
        g.r.move(0, g.px(g.el("face_east").cx), g.py(g.el("face_east").cy))
        assertEquals(g.idx("face_east"), g.r.primaryOf(0))
        assertTrue(g.r.isOwned(g.idx("face_east")))
        assertFalse(g.r.isOwned(g.idx("face_south")))
    }

    @Test
    fun slidingOntoAButtonAnotherFingerHoldsDoesNothing() {
        val g = rig(face())
        g.down(1, "face_east")
        g.down(0, "face_south")
        g.r.move(0, g.px(g.el("face_east").cx), g.py(g.el("face_east").cy))
        assertEquals(g.idx("face_south"), g.r.primaryOf(0))
        assertEquals(g.idx("face_east"), g.r.primaryOf(1))
    }

    @Test
    fun aButtonNeverSlidesOntoAnArmOrAStick() {
        val btn = PadElement("b", ElementType.BUTTON, 0.5f, 0.2f, 0.04f, 0.08f, binding = PadButton.L1)
        val g = rig(btn, dpad(), stick("s", StickSide.RIGHT, 0.8f, 0.5f, StickOriginMode.FIXED))
        g.down(0, "b")
        g.r.move(0, g.px(g.el("dpad_north").cx), g.py(g.el("dpad_north").cy))
        g.r.move(0, g.px(0.8f), g.py(0.5f))
        assertEquals(g.idx("b"), g.r.primaryOf(0))
        assertFalse(g.r.isOwned(g.idx("s")))
    }

    // ---- d-pad ------------------------------------------------------------

    @Test
    fun touchingAnArmPressesThatArmAndOwnsTheWholeGroup() {
        val g = rig(dpad())
        g.down(0, "dpad_north")
        assertEquals(setOf(Direction.NORTH), g.pressed())
        for (d in listOf("north", "south", "east", "west")) assertTrue(g.r.isOwned(g.idx("dpad_$d")))
        g.r.up(0)
        for (d in listOf("north", "south", "east", "west")) assertFalse(g.r.isOwned(g.idx("dpad_$d")))
        assertEquals(emptySet<String>(), g.pressed())
    }

    @Test
    fun aDiagonalCornerOfTheCrossPressesTwoArms() {
        val g = rig(dpad())
        val cx = g.px(0.2f)
        val cy = g.py(0.6f)
        val corner = 0.34f * dpadBase
        g.r.down(0, cx + corner, cy - corner)
        assertEquals(setOf(Direction.NORTH, Direction.EAST), g.pressed())
        g.r.up(0)
        g.r.down(0, cx - corner, cy + corner)
        assertEquals(setOf(Direction.SOUTH, Direction.WEST), g.pressed())
    }

    @Test
    fun theDpadCentrePressesNothing() {
        val g = rig(dpad())
        g.r.down(0, g.px(0.2f), g.py(0.6f))
        assertEquals(emptySet<String>(), g.pressed())
        // The finger is still the d-pad's owner and presses once it moves out.
        g.r.move(0, g.px(0.2f), g.py(0.6f) - 0.5f * dpadBase)
        assertEquals(setOf(Direction.NORTH), g.pressed())
    }

    @Test
    fun oppositeArmsNeverTogetherAndNeverMoreThanTwo() {
        val g = rig(dpad())
        g.down(0, "dpad_north")
        var y = g.py(0.6f) - 400f
        while (y <= g.py(0.6f) + 400f) {
            var x = g.px(0.2f) - 400f
            while (x <= g.px(0.2f) + 400f) {
                g.r.move(0, x, y)
                val p = g.pressed()
                assertFalse("$x,$y", Direction.NORTH in p && Direction.SOUTH in p)
                assertFalse("$x,$y", Direction.EAST in p && Direction.WEST in p)
                assertTrue("$x,$y", p.size <= 2)
                x += 7f
            }
            y += 7f
        }
    }

    @Test
    fun withDiagonalsOffTheCornerPressesOneArm() {
        val g = rig(dpad(diagonals = false))
        val corner = 0.34f * dpadBase
        g.r.down(0, g.px(0.2f) + corner, g.py(0.6f) - corner)
        assertEquals(1, g.pressed().size)
    }

    @Test
    fun driftingOffTheCrossKeepsTheNearestDirection() {
        val g = rig(dpad())
        g.down(0, "dpad_north")
        // Far above and a little right: outside every hit area.
        g.r.move(0, g.px(0.2f) + 40f, g.py(0.6f) - 900f)
        assertEquals(setOf(Direction.NORTH), g.pressed())
        g.r.move(0, g.px(0.2f) + 900f, g.py(0.6f) + 60f)
        assertEquals(setOf(Direction.EAST), g.pressed())
    }

    @Test
    fun aSecondFingerCannotTakeADpadAlreadyHeld() {
        val g = rig(dpad())
        g.down(0, "dpad_north")
        assertEquals(-1, g.down(1, "dpad_south"))
        assertEquals(setOf(Direction.NORTH), g.pressed())
    }

    // ---- stick zones ------------------------------------------------------

    @Test
    fun aTouchInAFloatingSticksZoneSummonsIt() {
        val g = rig(stick("ls", StickSide.LEFT, 0.2f, 0.5f, StickOriginMode.FLOATING))
        assertEquals(0, g.down(0, 0.4f, 0.1f))
        assertTrue(g.r.wasSummoned(0))
        // The right half belongs to no stick here.
        assertEquals(-1, g.down(1, 0.7f, 0.5f))
    }

    @Test
    fun aButtonInsideTheZoneBeatsTheZone() {
        val btn = PadElement("b", ElementType.BUTTON, 0.4f, 0.1f, 0.05f, 0.1f, binding = PadButton.L1)
        val g = rig(stick("ls", StickSide.LEFT, 0.2f, 0.5f, StickOriginMode.FLOATING), btn)
        assertEquals(g.idx("b"), g.down(0, 0.4f, 0.1f))
    }

    @Test
    fun aFixedStickIgnoresItsZone() {
        val g = rig(stick("ls", StickSide.LEFT, 0.2f, 0.5f, StickOriginMode.FIXED))
        assertEquals(-1, g.down(0, 0.4f, 0.1f))
        assertEquals(0, g.down(1, 0.2f, 0.5f)) // its own circle still works
    }

    @Test
    fun overlappingZonesGoToTheNearestHome() {
        val whole = Zone(0f, 0f, 1f, 1f)
        val a = stick("a", StickSide.LEFT, 0.2f, 0.5f, StickOriginMode.FLOATING).also { it.zone = whole }
        val b = stick("b", StickSide.RIGHT, 0.8f, 0.5f, StickOriginMode.FOLLOWING).also { it.zone = whole }
        val g = rig(a, b)
        assertEquals(g.idx("a"), g.down(0, 0.4f, 0.05f))
        g.r.up(0)
        assertEquals(g.idx("b"), g.down(0, 0.6f, 0.05f))
    }

    @Test
    fun aStickSummonedFromItsZoneDoesNotClickButOneTouchedOnItsCircleDoes() {
        val g = rig(stick("ls", StickSide.LEFT, 0.2f, 0.5f, StickOriginMode.FLOATING))
        g.down(0, 0.4f, 0.1f)
        assertTrue(g.r.wasSummoned(0))
        g.r.up(0)
        g.down(0, 0.2f, 0.5f)
        assertFalse(g.r.wasSummoned(0))
    }
}
