package com.controleremulator

import com.controleremulator.hid.XboxRumble
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class XboxRumbleTest {

    private fun report(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun parsesEightByteReport() {
        val r = XboxRumble.parse(report(0x0F, 0, 0, 50, 20, 30, 0, 0))!!
        assertEquals(0.5f, r.amplitude, 1e-6f)
        assertEquals(300L, r.durationMs)
    }

    @Test fun acceptsReportIdPrefix() {
        val r = XboxRumble.parse(report(0x03, 0x0F, 0, 0, 100, 0, 10, 0, 0))!!
        assertEquals(1f, r.amplitude, 1e-6f)
        assertEquals(100L, r.durationMs)
    }

    @Test fun nineBytesWithoutTheIdIsRejected() {
        assertNull(XboxRumble.parse(report(0x01, 0x0F, 0, 0, 100, 0, 10, 0, 0)))
    }

    @Test fun wrongLengthIsRejected() {
        assertNull(XboxRumble.parse(ByteArray(0)))
        assertNull(XboxRumble.parse(ByteArray(5)))
    }

    @Test fun allZeroStops() {
        val r = XboxRumble.parse(ByteArray(8))
        assertNotNull(r)
        assertEquals(0f, r!!.amplitude, 0f)
    }

    @Test fun disabledMaskSilencesMagnitudes() {
        assertEquals(0f, XboxRumble.parse(report(0x00, 100, 100, 100, 100, 10, 0, 0))!!.amplitude, 0f)
    }

    @Test fun usesLargestOfFour() {
        assertEquals(0.4f, XboxRumble.parse(report(0x0F, 10, 40, 20, 30, 10, 0, 0))!!.amplitude, 1e-6f)
        assertEquals(0.3f, XboxRumble.parse(report(0x0F, 30, 0, 0, 0, 10, 0, 0))!!.amplitude, 1e-6f)
    }

    @Test fun clampsAboveOneHundred() {
        assertEquals(1f, XboxRumble.parse(report(0x0F, 0, 0, 255, 0, 10, 0, 0))!!.amplitude, 0f)
    }

    @Test fun openEndedDurations() {
        assertEquals(2550L, XboxRumble.parse(report(0x0F, 50, 0, 0, 0, 0x00, 0, 0))!!.durationMs)
        assertEquals(2550L, XboxRumble.parse(report(0x0F, 50, 0, 0, 0, 0xFF, 0, 0))!!.durationMs)
        assertEquals(10L, XboxRumble.parse(report(0x0F, 50, 0, 0, 0, 0x01, 0, 0))!!.durationMs)
    }
}
