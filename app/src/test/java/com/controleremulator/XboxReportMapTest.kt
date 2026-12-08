package com.controleremulator

import com.controleremulator.hid.XboxBle
import org.junit.Assert.assertEquals
import org.junit.Test

class XboxReportMapTest {

    private val inputBits = mutableMapOf<Int, Int>()
    private val outputBits = mutableMapOf<Int, Int>()
    private var depth = 0

    /** Same HID short-item walk as HidDescriptorTest: size, count and ID are global state and persist. */
    private fun walk() {
        val b = XboxBle.REPORT_MAP
        var size = 0
        var count = 0
        var id = 0
        var i = 0
        while (i < b.size) {
            val prefix = b[i].toInt() and 0xFF
            val raw = prefix and 3
            val n = if (raw == 3) 4 else raw
            var data = 0
            for (k in 0 until n) data = data or ((b[i + 1 + k].toInt() and 0xFF) shl (8 * k))
            when (prefix and 0xFC) {
                0x74 -> size = data
                0x94 -> count = data
                0x84 -> id = data
                0x80 -> inputBits[id] = (inputBits[id] ?: 0) + size * count
                0x90 -> outputBits[id] = (outputBits[id] ?: 0) + size * count
                0xA0 -> depth++
                0xC0 -> depth--
            }
            i += 1 + n
        }
        assertEquals("walk must end exactly at the last byte", b.size, i)
    }

    @Test fun reportMapIsXboxDescriptorPlusKeyboardCollection() {
        assertEquals(XboxBle.XBOX_DESCRIPTOR_SIZE + KEYBOARD_COLLECTION_SIZE, XboxBle.REPORT_MAP.size)
    }

    @Test fun xboxDescriptorIsUntouched() {
        val b = XboxBle.REPORT_MAP
        // Gamepad Application collection opens, and the Xbox descriptor's last byte closes it.
        assertEquals(0x05, b[0].toInt() and 0xFF)
        assertEquals(0x01, b[1].toInt() and 0xFF)
        assertEquals(0x09, b[2].toInt() and 0xFF)
        assertEquals(0x05, b[3].toInt() and 0xFF)
        assertEquals(0xC0, b[XboxBle.XBOX_DESCRIPTOR_SIZE - 1].toInt() and 0xFF)
        // The keyboard collection follows: Generic Desktop, Keyboard.
        assertEquals(0x05, b[XboxBle.XBOX_DESCRIPTOR_SIZE].toInt() and 0xFF)
        assertEquals(0x09, b[XboxBle.XBOX_DESCRIPTOR_SIZE + 2].toInt() and 0xFF)
        assertEquals(0x06, b[XboxBle.XBOX_DESCRIPTOR_SIZE + 3].toInt() and 0xFF)
    }

    @Test fun reportSizesMatchTheConstants() {
        walk()
        assertEquals(128, inputBits[XboxBle.INPUT_REPORT_ID])
        assertEquals(XboxBle.INPUT_REPORT_SIZE * 8, inputBits[XboxBle.INPUT_REPORT_ID])
        assertEquals(64, inputBits[XboxBle.KEYBOARD_REPORT_ID])
        assertEquals(XboxBle.KEYBOARD_REPORT_SIZE * 8, inputBits[XboxBle.KEYBOARD_REPORT_ID])
        assertEquals(64, outputBits[XboxBle.OUTPUT_REPORT_ID])
        assertEquals(XboxBle.OUTPUT_REPORT_SIZE * 8, outputBits[XboxBle.OUTPUT_REPORT_ID])
        assertEquals(2, inputBits.size)
        assertEquals(1, outputBits.size)
        assertEquals(0, depth)
    }

    private companion object {
        /** Length of the appended keyboard top-level collection (XboxBle.KEYBOARD_HEX). */
        const val KEYBOARD_COLLECTION_SIZE = 47
    }
}
