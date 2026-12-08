package com.controleremulator

import com.controleremulator.hid.HidDescriptor
import com.controleremulator.hid.HidReportEncoder
import com.controleremulator.hid.PadButton
import com.controleremulator.hid.PadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HidReportEncoderTest {

    private val encoder = HidReportEncoder()

    private fun u(b: Byte): Int = b.toInt() and 0xFF

    private fun encode(block: PadState.() -> Unit = {}): ByteArray =
        encoder.encode(PadState().apply(block))

    @Test
    fun restIsCentredWithNullHat() {
        val r = encode()
        assertEquals(10, r.size)
        assertEquals(1, u(r[0]))
        for (i in 1..4) assertEquals("axis byte $i", 128, u(r[i]))
        assertEquals(0, u(r[5]))
        assertEquals(0, u(r[6]))
        assertEquals(0x0F, u(r[7]))
        assertEquals(0, u(r[8]))
        assertEquals(0, u(r[9]))
    }

    @Test
    fun fullDeflectionPerStickAxis() {
        assertEquals(255, u(encode { leftX = 1f }[1]))
        assertEquals(0, u(encode { leftX = -1f }[1]))
        assertEquals(255, u(encode { leftY = 1f }[2]))
        assertEquals(0, u(encode { leftY = -1f }[2]))
        assertEquals(255, u(encode { rightX = 1f }[3]))
        assertEquals(0, u(encode { rightX = -1f }[3]))
        assertEquals(255, u(encode { rightY = 1f }[4]))
        assertEquals(0, u(encode { rightY = -1f }[4]))
    }

    @Test
    fun yDownIsNotInverted() {
        // y positive = down on screen; HID Y larger = down as well.
        assertTrue(u(encode { leftY = 0.5f }[2]) > 128)
        assertTrue(u(encode { leftY = -0.5f }[2]) < 128)
        assertTrue(u(encode { rightY = 0.5f }[4]) > 128)
        assertTrue(u(encode { rightY = -0.5f }[4]) < 128)
    }

    @Test
    fun axesDoNotLeakIntoEachOther() {
        val r = encode { leftX = 1f }
        assertEquals(128, u(r[2]))
        assertEquals(128, u(r[3]))
        assertEquals(128, u(r[4]))
    }

    @Test
    fun allEightHatDirections() {
        fun hat(up: Boolean, down: Boolean, left: Boolean, right: Boolean) =
            u(encode { setDpad(up, down, left, right) }[7])
        assertEquals(0, hat(true, false, false, false))
        assertEquals(1, hat(true, false, false, true))
        assertEquals(2, hat(false, false, false, true))
        assertEquals(3, hat(false, true, false, true))
        assertEquals(4, hat(false, true, false, false))
        assertEquals(5, hat(false, true, true, false))
        assertEquals(6, hat(false, false, true, false))
        assertEquals(7, hat(true, false, true, false))
    }

    @Test
    fun opposingDirectionsResolveToCentre() {
        assertEquals(0x0F, u(encode { setDpad(true, true, false, false) }[7]))
        assertEquals(0x0F, u(encode { setDpad(false, false, true, true) }[7]))
        assertEquals(0x0F, u(encode { setDpad(true, true, true, true) }[7]))
        // One axis cancelled, the other still counts.
        assertEquals(2, u(encode { setDpad(true, true, false, true) }[7]))
        assertEquals(0, u(encode { setDpad(true, false, true, true) }[7]))
    }

    @Test
    fun hatHighNibbleIsAlwaysZero() {
        for (mask in 0 until 16) {
            val r = encode { setDpad(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0, mask and 8 != 0) }
            assertEquals(0, u(r[7]) and 0xF0)
        }
    }

    @Test
    fun buttonsLandInTheRightBytes() {
        val r = encode { setButton(PadButton.A, true); setButton(PadButton.R1, true) }
        assertEquals(0x01 or 0x80, u(r[8]))
        assertEquals(0, u(r[9]))
        val r2 = encode { setButton(PadButton.L2, true); setButton(PadButton.THUMB_R, true) }
        assertEquals(0, u(r2[8]))
        assertEquals(0x01 or 0x40, u(r2[9]))
    }

    @Test
    fun unusedBitsAreNeverSet() {
        val r = encode { buttons = -1 }
        assertEquals(0, u(r[8]) and 0x24)  // bits 2 and 5
        assertEquals(0xFF and 0x24.inv(), u(r[8]))
        assertEquals(0x7F, u(r[9]))        // bit 15 padding stays clear
        val r2 = encode { buttons = PadButton.UNUSED_MASK }
        assertEquals(0, u(r2[8]))
        assertEquals(0, u(r2[9]))
    }

    @Test
    fun outOfRangeFloatsAreClamped() {
        val r = encode {
            leftX = 5f; leftY = -5f; rightX = Float.POSITIVE_INFINITY; rightY = Float.NEGATIVE_INFINITY
            l2 = 3f; r2 = -3f
        }
        assertEquals(255, u(r[1]))
        assertEquals(0, u(r[2]))
        assertEquals(255, u(r[3]))
        assertEquals(0, u(r[4]))
        assertEquals(255, u(r[5]))
        assertEquals(0, u(r[6]))
    }

    @Test
    fun nanNeverProducesGarbage() {
        val r = encode { leftX = Float.NaN; leftY = Float.NaN; l2 = Float.NaN }
        assertEquals(128, u(r[1]))
        assertEquals(128, u(r[2]))
        assertEquals(0, u(r[5]))
    }

    @Test
    fun triggerRange() {
        assertEquals(0, u(encode { l2 = 0f }[5]))
        assertEquals(255, u(encode { l2 = 1f }[5]))
        val mid = u(encode { r2 = 0.5f }[6])
        assertTrue(mid in 127..128)
        assertEquals(0, u(encode { l2 = 1f }[6]))  // L2 does not leak into R2
    }

    @Test
    fun payloadIsReportWithoutId() {
        val r = encode { leftX = 1f; setButton(PadButton.B, true) }
        val p = encoder.payload()
        assertEquals(HidDescriptor.REPORT_SIZE, p.size)
        for (i in p.indices) assertEquals(r[i + 1], p[i])
    }

    @Test
    fun bufferIsReused() {
        val a = encoder.encode(PadState())
        val b = encoder.encode(PadState().apply { leftX = 1f })
        assertSame(a, b)
    }

    @Test
    fun descriptorIsWellFormedEnough() {
        val d = HidDescriptor.BYTES
        assertEquals(0x05, u(d[0]))
        assertEquals(0xC0, u(d[d.size - 1]))
        // Collection opens once and closes once.
        var opens = 0
        var closes = 0
        var i = 0
        while (i < d.size) {
            val prefix = u(d[i])
            val size = when (prefix and 0x03) { 3 -> 4; else -> prefix and 0x03 }
            if (prefix == 0xA1) opens++
            if (prefix == 0xC0) closes++
            i += 1 + size
        }
        assertEquals(i, d.size)
        assertEquals(opens, closes)
    }
}
