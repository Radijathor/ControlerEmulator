package com.controleremulator

import com.controleremulator.layout.LayoutNaming
import com.controleremulator.layout.LayoutPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LayoutNamingTest {

    @Test
    fun defaultCopyNameAppendsCopy() {
        assertEquals("Modern copy", LayoutNaming.defaultCopyName("Modern"))
        assertEquals("Mine copy", LayoutNaming.defaultCopyName("  Mine "))
    }

    @Test
    fun cleanNameTrimsAndRefusesBlank() {
        assertEquals("My pad", LayoutNaming.cleanName("  My pad \n"))
        assertNull(LayoutNaming.cleanName("   "))
        assertNull(LayoutNaming.cleanName(""))
        assertNull(LayoutNaming.cleanName(null))
    }

    @Test
    fun deletingTheActiveLayoutFallsBackToModern() {
        assertEquals(LayoutPresets.MODERN_ID, LayoutNaming.activeIdAfterDelete("layout-a", "layout-a"))
        assertEquals(LayoutPresets.MODERN_ID, LayoutNaming.activeIdAfterDelete("layout-a", null))
    }

    @Test
    fun deletingAnotherLayoutKeepsTheActiveOne() {
        assertEquals("layout-b", LayoutNaming.activeIdAfterDelete("layout-a", "layout-b"))
    }
}
