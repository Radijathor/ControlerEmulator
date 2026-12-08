package com.controleremulator

import com.controleremulator.layout.ElementType
import com.controleremulator.layout.LayoutPresets
import com.controleremulator.layout.StickOriginMode
import com.controleremulator.layout.StickSide
import com.controleremulator.layout.applyLegacyStickModes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StickModeMigrationTest {

    @Test
    fun sticksTakeTheModeOfTheirSide() {
        val layout = LayoutPresets.modern()
        applyLegacyStickModes(layout, StickOriginMode.FIXED, StickOriginMode.FOLLOWING)
        val sticks = layout.elements.filter { it.type == ElementType.STICK }
        assertTrue(sticks.isNotEmpty())
        for (s in sticks) {
            val expected = if (s.side == StickSide.LEFT) StickOriginMode.FIXED else StickOriginMode.FOLLOWING
            assertEquals(expected, s.originMode)
        }
    }

    @Test
    fun otherElementsAreUntouched() {
        val layout = LayoutPresets.modern()
        val before = layout.elements.filter { it.type != ElementType.STICK }.map { it.copy() }
        applyLegacyStickModes(layout, StickOriginMode.FIXED, StickOriginMode.FIXED)
        val after = layout.elements.filter { it.type != ElementType.STICK }
        assertEquals(before, after)
    }

    @Test
    fun applyingTwiceGivesTheSameResult() {
        val once = LayoutPresets.retro()
        applyLegacyStickModes(once, StickOriginMode.FOLLOWING, StickOriginMode.FIXED)
        val twice = once.deepCopy()
        applyLegacyStickModes(twice, StickOriginMode.FOLLOWING, StickOriginMode.FIXED)
        assertEquals(once, twice)
    }
}
