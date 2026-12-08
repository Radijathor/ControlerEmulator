package com.controleremulator

import com.controleremulator.hid.HidDescriptor
import com.controleremulator.hid.HidKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HidDescriptorTest {

    /**
     * Input bits per report ID plus the final collection depth, found by walking
     * the descriptor as HID short items. Size/count/ID are global state in HID,
     * so they persist across collections.
     */
    private class Walk(
        val inputBits: Map<Int, Int>,
        val outputBits: Map<Int, Int>,
        val depth: Int,
        val usagePages: List<Int>,
    )

    private fun walk(): Walk {
        val b = HidDescriptor.BYTES
        var size = 0
        var count = 0
        var id = 0
        var depth = 0
        val bits = mutableMapOf<Int, Int>()
        val outBits = mutableMapOf<Int, Int>()
        val pages = mutableListOf<Int>()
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
                0x80 -> bits[id] = (bits[id] ?: 0) + size * count
                0x90 -> outBits[id] = (outBits[id] ?: 0) + size * count
                0x04 -> pages += data
                0xA0 -> depth++
                0xC0 -> depth--
            }
            i += 1 + n
        }
        assertEquals("walk must end exactly at the last byte", b.size, i)
        return Walk(bits, outBits, depth, pages)
    }

    @Test fun reportSizes() {
        val bits = walk().inputBits
        assertEquals(72, bits[HidDescriptor.REPORT_ID])
        assertEquals(64, bits[HidDescriptor.KEYBOARD_REPORT_ID])
        assertEquals(72, bits[HidDescriptor.BRIDGE_REPORT_ID])
        assertEquals(3, bits.size)
    }

    @Test fun onlyTheBridgeHasAnOutputReport() {
        val out = walk().outputBits
        assertEquals(8, out[HidDescriptor.BRIDGE_REPORT_ID])
        assertEquals(1, out.size)
    }

    @Test fun bridgeUsagePageIsTheVendorPage() {
        // The 2-byte Usage Page item is 0x06 lo hi; the walk decoded it little-endian.
        assertEquals(0xFF43, walk().usagePages.last()) // the bridge collection is the last one
        assertEquals(0xFF43, HidDescriptor.BRIDGE_USAGE_PAGE)
    }

    @Test fun collectionsBalance() {
        assertEquals(0, walk().depth)
    }

    @Test fun everySendableKeyIsInsideTheDeclaredRange() {
        for (k in HidKeys.ALL) {
            if (!HidKeys.isModifier(k.usage)) {
                assertTrue("${k.label} 0x%02X".format(k.usage), k.usage <= HidDescriptor.KEYBOARD_MAX_USAGE)
            }
        }
    }

    @Test fun noDuplicateUsages() {
        val usages = HidKeys.ALL.map { it.usage }
        assertEquals(usages.size, usages.toSet().size)
    }
}
