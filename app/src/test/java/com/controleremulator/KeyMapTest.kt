package com.controleremulator

import com.controleremulator.hid.HidKeys
import com.controleremulator.keymap.KeyMap
import com.controleremulator.keymap.PadInput
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class KeyMapTest {

    @Test fun defaultRoundTrips() {
        assertEquals(KeyMap.DEFAULT, KeyMap.fromJson(KeyMap.DEFAULT.toJson()))
    }

    @Test fun withChangesOnlyOneInput() {
        val m = KeyMap.DEFAULT.with(PadInput.A, HidKeys.ENTER)
        for (i in PadInput.entries) {
            val expected = if (i == PadInput.A) HidKeys.ENTER else KeyMap.DEFAULT.usageFor(i)
            assertEquals(i.name, expected, m.usageFor(i))
        }
    }

    @Test fun customMapRoundTrips() {
        val m = KeyMap.DEFAULT.with(PadInput.A, HidKeys.ENTER).with(PadInput.B, HidKeys.NONE)
        assertEquals(m, KeyMap.fromJson(m.toJson()))
    }

    @Test fun missingInputKeepsDefault() {
        val json = JSONObject().put("schema", 1).put("bindings", JSONObject().put("A", HidKeys.ENTER)).toString()
        val m = KeyMap.fromJson(json)
        assertEquals(HidKeys.ENTER, m.usageFor(PadInput.A))
        assertEquals(KeyMap.DEFAULT.usageFor(PadInput.B), m.usageFor(PadInput.B))
    }

    @Test fun unknownInputNameIgnored() {
        val json = JSONObject().put("schema", 1).put("bindings", JSONObject().put("NOT_AN_INPUT", 4)).toString()
        assertEquals(KeyMap.DEFAULT, KeyMap.fromJson(json))
    }

    @Test fun garbageYieldsDefault() {
        assertEquals(KeyMap.DEFAULT, KeyMap.fromJson("not json {"))
        assertEquals(KeyMap.DEFAULT, KeyMap.fromJson(null))
        assertEquals(KeyMap.DEFAULT, KeyMap.fromJson(""))
    }

    @Test fun newerSchemaYieldsDefault() {
        val json = JSONObject().put("schema", KeyMap.SCHEMA + 1)
            .put("bindings", JSONObject().put("A", HidKeys.ENTER)).toString()
        assertEquals(KeyMap.DEFAULT, KeyMap.fromJson(json))
    }

    @Test fun unknownUsageFallsBackToThatInputsDefault() {
        val json = JSONObject().put("schema", 1).put("bindings", JSONObject().put("A", 0x99)).toString()
        val m = KeyMap.fromJson(json)
        assertEquals(KeyMap.DEFAULT.usageFor(PadInput.A), m.usageFor(PadInput.A))
        assertNotEquals(0x99, m.usageFor(PadInput.A))
    }

    @Test(expected = IllegalArgumentException::class)
    fun withUnknownUsageThrows() {
        KeyMap.DEFAULT.with(PadInput.A, 0x99)
    }
}
