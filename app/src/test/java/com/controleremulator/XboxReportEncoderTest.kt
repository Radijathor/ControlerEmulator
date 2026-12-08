package com.controleremulator

import com.controleremulator.hid.PadButton
import com.controleremulator.hid.PadState
import com.controleremulator.hid.XboxBle
import com.controleremulator.hid.XboxReportEncoder
import org.junit.Assert.assertEquals
import org.junit.Test

class XboxReportEncoderTest {

    private fun encode(block: PadState.() -> Unit = {}): ByteArray {
        val s = PadState().apply(block)
        val out = ByteArray(XboxBle.INPUT_REPORT_SIZE)
        XboxReportEncoder.encode(s, out)
        return out
    }

    private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun buttons(b: ByteArray) = u16(b, 13)

    @Test fun centreIsNeutral() {
        val r = encode()
        for (at in intArrayOf(0, 2, 4, 6)) assertEquals(32768, u16(r, at))
        assertEquals(0, u16(r, 8))
        assertEquals(0, u16(r, 10))
        assertEquals(0, r[12].toInt())
        assertEquals(0, buttons(r))
        assertEquals(0, r[15].toInt())
    }

    @Test fun extremesAndYIsNotInverted() {
        val lo = encode { leftX = -1f; leftY = -1f; rightX = -1f; rightY = -1f }
        assertEquals(1, u16(lo, 0)) // 32768 - 32767
        assertEquals(1, u16(lo, 2))
        assertEquals(1, u16(lo, 4))
        assertEquals(1, u16(lo, 6))
        val hi = encode { leftX = 1f; leftY = 1f; rightX = 1f; rightY = 1f }
        assertEquals(65535, u16(hi, 0))
        assertEquals(65535, u16(hi, 2)) // down stays large
        assertEquals(65535, u16(hi, 4))
        assertEquals(65535, u16(hi, 6))
    }

    @Test fun outOfRangeIsClamped() {
        val r = encode { leftX = 5f; leftY = -5f }
        assertEquals(65535, u16(r, 0))
        assertEquals(0, u16(r, 2))
    }

    @Test fun littleEndianAndAxisPlacement() {
        val r = encode { rightY = 1f }
        assertEquals(0xFF, r[6].toInt() and 0xFF)
        assertEquals(0xFF, r[7].toInt() and 0xFF)
        assertEquals(32768, u16(r, 4))
    }

    @Test fun analogTriggers() {
        val r = encode { l2 = 0.5f; r2 = 1f }
        assertEquals(512, u16(r, 8)) // round(511.5)
        assertEquals(1023, u16(r, 10))
        assertEquals(0, r[9].toInt() and 0xFC) // only the low 10 bits are used
    }

    @Test fun digitalTriggerForcesFull() {
        val r = encode { setButton(PadButton.L2, true); setButton(PadButton.R2, true) }
        assertEquals(1023, u16(r, 8))
        assertEquals(1023, u16(r, 10))
        val one = encode { setButton(PadButton.R2, true) }
        assertEquals(0, u16(one, 8))
        assertEquals(1023, u16(one, 10))
    }

    @Test fun allHatDirections() {
        fun hat(u: Boolean, d: Boolean, l: Boolean, r: Boolean) =
            encode { setDpad(u, d, l, r) }[12].toInt()
        assertEquals(1, hat(true, false, false, false))
        assertEquals(2, hat(true, false, false, true))
        assertEquals(3, hat(false, false, false, true))
        assertEquals(4, hat(false, true, false, true))
        assertEquals(5, hat(false, true, false, false))
        assertEquals(6, hat(false, true, true, false))
        assertEquals(7, hat(false, false, true, false))
        assertEquals(8, hat(true, false, true, false))
        assertEquals(0, hat(false, false, false, false))
    }

    @Test fun oppositeDirectionsCentre() {
        fun hat(u: Boolean, d: Boolean, l: Boolean, r: Boolean) =
            encode { setDpad(u, d, l, r) }[12].toInt()
        assertEquals(0, hat(true, true, false, false))
        assertEquals(0, hat(false, false, true, true))
        assertEquals(0, hat(true, true, true, true))
    }

    @Test fun eachButtonSetsItsOwnBit() {
        val all = mapOf(
            PadButton.A to 0, PadButton.B to 1, PadButton.X to 3, PadButton.Y to 4,
            PadButton.L1 to 6, PadButton.R1 to 7, PadButton.SELECT to 10, PadButton.START to 11,
            PadButton.MODE to 12, PadButton.THUMB_L to 13, PadButton.THUMB_R to 14,
        )
        for ((pad, bit) in all) {
            assertEquals("button $pad", 1 shl bit, buttons(encode { setButton(pad, true) }))
        }
    }

    @Test fun triggerBitsAndUnusedBitsNeverReachTheButtonBytes() {
        val r = encode { buttons = -1 } // every bit set
        assertEquals(XboxBle.BUTTON_MASK, buttons(r))
        for (bit in intArrayOf(2, 5, PadButton.L2, PadButton.R2, 15)) {
            assertEquals("bit $bit", 0, buttons(r) and (1 shl bit))
        }
        assertEquals(0, buttons(encode { setButton(PadButton.L2, true); setButton(PadButton.R2, true) }))
    }
}
