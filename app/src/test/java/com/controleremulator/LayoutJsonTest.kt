package com.controleremulator

import com.controleremulator.hid.PadButton
import com.controleremulator.layout.Direction
import com.controleremulator.layout.ElementType
import com.controleremulator.layout.LayoutJson
import com.controleremulator.layout.LayoutPresets
import com.controleremulator.layout.PadLayout
import com.controleremulator.layout.StickSide
import com.controleremulator.layout.UnsupportedSchemaException
import com.controleremulator.layout.Zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LayoutJsonTest {

    @Test
    fun directionGroupAndZoneRoundTrip() {
        val l = LayoutPresets.modern()
        l.elements.first { it.type == ElementType.STICK && it.side == StickSide.LEFT }.zone =
            Zone(0.05f, 0.1f, 0.45f, 0.9f)
        val back = LayoutJson.decode(LayoutJson.encode(l))
        assertEquals(l, back)
        assertEquals(Direction.WEST, back.findById("dpad_west")!!.direction)
        assertEquals(PadLayout.GROUP_DPAD, back.findById("dpad_west")!!.group)
        assertEquals(Zone(0.05f, 0.1f, 0.45f, 0.9f), back.findById("left_stick")!!.zone)
        assertNull(back.findById("right_stick")!!.zone)
    }

    @Test
    fun zoneIsOmittedWhenNull() {
        val text = LayoutJson.encode(LayoutPresets.retro())
        assertFalse(text.contains("\"zone\""))
        assertTrue(text.contains("\"schema\": 2"))
    }

    @Test
    fun schemaOneClusterAndDpadAreSplitOnDecode() {
        val json = """
            {"schema":1,"id":"old","name":"Old","designedAspect":2.0,"elements":[
              {"id":"dpad","type":"DPAD_AREA","cx":0.2,"cy":0.6,"rx":0.1,"ry":0.2,"diagonals":false},
              {"id":"face","type":"BUTTON_CLUSTER","cx":0.8,"cy":0.5,"rx":0.1,"ry":0.2,
               "directionBindings":{"north":${PadButton.Y},"south":${PadButton.A}}},
              {"id":"l1","type":"BUTTON","cx":0.1,"cy":0.1,"rx":0.05,"ry":0.05,"binding":${PadButton.L1}}
            ]}
        """.trimIndent()
        val l = LayoutJson.decode(json)
        assertEquals(2, l.schema)
        assertEquals(4, l.groupMembers(PadLayout.GROUP_DPAD).size)
        assertEquals(false, l.findById("dpad_east")!!.diagonals)
        assertEquals(2, l.groupMembers(PadLayout.GROUP_FACE).size)
        assertEquals(PadButton.Y, l.findById("face_north")!!.binding)
        assertEquals(PadButton.L1, l.findById("l1")!!.binding)
        assertTrue(l.elements.none { it.type == ElementType.BUTTON_CLUSTER || it.type == ElementType.DPAD_AREA })
    }

    @Test
    fun schemaThreeIsStillRejected() {
        try {
            LayoutJson.decode("""{"schema":3,"id":"x","name":"x","designedAspect":2.0,"elements":[]}""")
            fail("expected UnsupportedSchemaException")
        } catch (e: UnsupportedSchemaException) {
            assertEquals(3, e.found)
        }
    }
}
