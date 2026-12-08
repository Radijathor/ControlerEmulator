package com.controleremulator

import com.controleremulator.layout.AspectFitter
import com.controleremulator.layout.LayoutJson
import com.controleremulator.layout.LayoutPresets
import com.controleremulator.pad.PadPalette
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PadColoursTest {

    @Test
    fun jsonRoundTripWithBothColours() {
        val l = LayoutPresets.modern()
        l.backgroundColor = 0xFF112233.toInt()
        l.buttonColor = 0xFFE53935.toInt()
        val text = LayoutJson.encode(l)
        assertTrue(text.contains("\"backgroundColor\": \"#112233\""))
        assertTrue(text.contains("\"buttonColor\": \"#E53935\""))
        assertTrue(text.contains("\"schema\": 2"))
        val back = LayoutJson.decode(text)
        assertEquals(0xFF112233.toInt(), back.backgroundColor)
        assertEquals(0xFFE53935.toInt(), back.buttonColor)
        assertEquals(l, back)
    }

    @Test
    fun nullColoursAreOmittedAndReadBackNull() {
        val text = LayoutJson.encode(LayoutPresets.modern())
        assertFalse(text.contains("backgroundColor"))
        assertFalse(text.contains("buttonColor"))
        val back = LayoutJson.decode(text)
        assertNull(back.backgroundColor)
        assertNull(back.buttonColor)
    }

    @Test
    fun malformedColourReadsAsNull() {
        for (bad in listOf("red", "#12345", "#GG0000", "112233", "#-12345", "")) {
            val o = LayoutJson.toJson(LayoutPresets.modern())
            o.put("backgroundColor", bad)
            o.put("buttonColor", bad)
            val back = LayoutJson.fromJson(JSONObject(o.toString()))
            assertNull("background '$bad'", back.backgroundColor)
            assertNull("buttons '$bad'", back.buttonColor)
        }
        val o = LayoutJson.toJson(LayoutPresets.modern())
        o.put("backgroundColor", 123)
        assertNull(LayoutJson.fromJson(JSONObject(o.toString())).backgroundColor)
    }

    @Test
    fun deepCopyAndFitterKeepColours() {
        val l = LayoutPresets.modern()
        l.backgroundColor = 0xFF010203.toInt()
        l.buttonColor = 0xFF0A0B0C.toInt()
        val copy = l.deepCopy()
        assertEquals(l.backgroundColor, copy.backgroundColor)
        assertEquals(l.buttonColor, copy.buttonColor)
        for (aspect in listOf(l.designedAspect, 1.5f, 2.6f)) {
            val fitted = AspectFitter.fit(l, aspect)
            assertEquals(l.backgroundColor, fitted.backgroundColor)
            assertEquals(l.buttonColor, fitted.buttonColor)
        }
    }

    @Test
    fun nullButtonColourIsTheOldLook() {
        val p = PadPalette.from(null)
        assertEquals(0xFF1B1E26.toInt(), p.fill)
        assertEquals(0xFF39404E.toInt(), p.knob)
        assertEquals(0xFFF2F4F8.toInt(), p.stroke)
        assertEquals(0xFFF2F4F8.toInt(), p.label)
        assertEquals(0xFF08111A.toInt(), p.labelPressed)
        assertEquals(0xFF4FC3F7.toInt(), p.accent)
        assertEquals(0xFFB3E5FC.toInt(), p.accentLight)
    }

    @Test
    fun lightFillGetsDarkInkAndDarkerKnob() {
        val fill = 0xFFEEEEEE.toInt()
        val p = PadPalette.from(fill)
        assertEquals(fill, p.fill)
        assertEquals(0xFF101318.toInt(), p.label)
        assertEquals(0xFF101318.toInt(), p.stroke)
        assertEquals(PadPalette.blend(fill, 0xFF000000.toInt(), 0.15f), p.knob)
        assertTrue(PadPalette.luminance(p.knob) < PadPalette.luminance(fill))
        assertEquals(0xFF08111A.toInt(), p.labelPressed)
    }

    @Test
    fun darkFillGetsLightInkAndLighterKnob() {
        val fill = 0xFF223344.toInt()
        val p = PadPalette.from(fill)
        assertEquals(0xFFF2F4F8.toInt(), p.label)
        assertEquals(0xFFF2F4F8.toInt(), p.stroke)
        assertEquals(PadPalette.blend(fill, 0xFFFFFFFF.toInt(), 0.15f), p.knob)
        assertTrue(PadPalette.luminance(p.knob) > PadPalette.luminance(fill))
        assertEquals(PadPalette.blend(fill, 0xFFFFFFFF.toInt(), 0.55f), p.accent)
        assertEquals(PadPalette.blend(fill, 0xFFFFFFFF.toInt(), 0.80f), p.accentLight)
    }
}
