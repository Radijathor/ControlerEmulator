package com.controleremulator

import com.controleremulator.hid.OutputMode
import com.controleremulator.hid.Wire
import com.controleremulator.hid.WireSelect
import org.junit.Assert.assertEquals
import org.junit.Test

class WireSelectTest {
    private val now = 10_000_000_000L
    private val t = WireSelect.BRIDGE_TIMEOUT_NANOS

    @Test fun keyboardWinsEvenWithFreshHeartbeat() {
        assertEquals(Wire.KEYBOARD, WireSelect.select(OutputMode.KEYBOARD, now - 1, now))
    }

    @Test fun gamepadWhenNoHeartbeatEverSeen() {
        assertEquals(Wire.GAMEPAD, WireSelect.select(OutputMode.GAMEPAD, 0L, now))
    }

    @Test fun bridgeWithinTimeout() {
        assertEquals(Wire.BRIDGE, WireSelect.select(OutputMode.GAMEPAD, now - (t - 1), now))
    }

    @Test fun gamepadAfterTimeout() {
        assertEquals(Wire.GAMEPAD, WireSelect.select(OutputMode.GAMEPAD, now - (t + 1), now))
    }

    @Test fun exactlyAtBoundaryIsGamepad() {
        assertEquals(Wire.GAMEPAD, WireSelect.select(OutputMode.GAMEPAD, now - t, now))
    }
}
