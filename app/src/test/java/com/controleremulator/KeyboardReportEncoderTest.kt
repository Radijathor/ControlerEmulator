package com.controleremulator

import com.controleremulator.hid.HidKeys
import com.controleremulator.hid.KeyboardReportEncoder
import com.controleremulator.hid.KeyboardState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardReportEncoderTest {

    @Test fun emptyIsEightZeros() {
        assertArrayEquals(ByteArray(8), KeyboardReportEncoder.encode(KeyboardState()))
    }

    @Test fun modifiersLandInByteZero() {
        val s = KeyboardState().apply {
            modifiers = HidKeys.modifierBit(HidKeys.LEFT_CTRL) or HidKeys.modifierBit(HidKeys.RIGHT_GUI)
        }
        val b = KeyboardReportEncoder.encode(s)
        assertEquals(0x81, b[0].toInt() and 0xFF)
        assertEquals(0, b[1].toInt())
    }

    @Test fun keysFillSlotsInOrderAndReservedStaysZero() {
        val s = KeyboardState()
        for (u in listOf(0x04, 0x05, 0x06, 0x07, 0x08, 0x09)) s.add(u)
        s.modifiers = 0x02
        assertArrayEquals(byteArrayOf(2, 0, 4, 5, 6, 7, 8, 9), KeyboardReportEncoder.encode(s))
    }

    @Test fun addRejectsNoneDuplicatesAndOverflow() {
        val s = KeyboardState()
        assertEquals(false, s.add(HidKeys.NONE))
        assertEquals(true, s.add(4))
        assertEquals(false, s.add(4))
        for (u in 5..9) s.add(u)
        assertEquals(false, s.add(10))
        assertEquals(6, s.count)
    }
}
