package com.controleremulator

import com.controleremulator.hid.PadButton
import com.controleremulator.layout.Direction
import com.controleremulator.layout.ElementType
import com.controleremulator.layout.LayoutPresets
import com.controleremulator.layout.PadLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LayoutPresetsTest {

    @Test
    fun presetsAreSplitIntoGroupedControls() {
        for (p in LayoutPresets.all()) {
            val arms = p.elements.filter { it.type == ElementType.DPAD_BUTTON }
            assertEquals(p.id, 4, arms.size)
            assertEquals(
                setOf(Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST),
                arms.map { it.direction }.toSet(),
            )
            assertEquals(arms.map { it.id }, p.groupMembers(PadLayout.GROUP_DPAD).map { it.id })

            val face = p.groupMembers(PadLayout.GROUP_FACE)
            assertEquals(p.id, 4, face.size)
            assertEquals(
                setOf(PadButton.A, PadButton.B, PadButton.X, PadButton.Y),
                face.map { it.binding }.toSet(),
            )
            assertEquals(true, face.all { it.type == ElementType.BUTTON })

            assertFalse(
                p.elements.any { it.type == ElementType.BUTTON_CLUSTER || it.type == ElementType.DPAD_AREA },
            )
            assertEquals(PadLayout.SCHEMA_VERSION, p.schema)
        }
    }
}
