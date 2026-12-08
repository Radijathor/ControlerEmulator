package com.controleremulator.hid

/** Which HID report channel currently carries the phone's input. */
enum class Wire { GAMEPAD, KEYBOARD, BRIDGE }

/**
 * Picks the channel input goes out on. Pure so the timing rule can be tested
 * without a Bluetooth stack.
 */
object WireSelect {
    /** Three missed heartbeats (the bridge sends one every 500 ms). */
    const val BRIDGE_TIMEOUT_NANOS = 1_500_000_000L

    /**
     * [lastHeartbeatNanos] of 0 means none was ever seen, which must not be read
     * as a timestamp: nanoTime has an arbitrary origin and can be small.
     */
    fun select(mode: OutputMode, lastHeartbeatNanos: Long, nowNanos: Long): Wire = when {
        mode == OutputMode.KEYBOARD -> Wire.KEYBOARD
        lastHeartbeatNanos != 0L && nowNanos - lastHeartbeatNanos < BRIDGE_TIMEOUT_NANOS -> Wire.BRIDGE
        else -> Wire.GAMEPAD
    }
}
