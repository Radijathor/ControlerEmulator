package com.controleremulator.hid

import kotlin.math.roundToInt

/**
 * Turns a [PadState] into the 16-byte Xbox input report 1 (layout in [XboxBle]).
 *
 * Pure and allocation-free: the caller owns the output buffer, so the sender
 * thread can reuse one array for every frame.
 */
object XboxReportEncoder {

    private const val TRIGGER_MAX = 1023

    fun encode(state: PadState, out: ByteArray) {
        require(out.size >= XboxBle.INPUT_REPORT_SIZE) { "report buffer too small: ${out.size}" }

        // Y is not inverted: PadState and HID are both down-positive, and
        // xinputhid does the flip to XInput's up-positive itself.
        putU16(out, 0, axis(state.leftX))
        putU16(out, 2, axis(state.leftY))
        putU16(out, 4, axis(state.rightX))
        putU16(out, 6, axis(state.rightY))

        putU16(out, 8, trigger(state.l2, state.isButton(PadButton.L2)))
        putU16(out, 10, trigger(state.r2, state.isButton(PadButton.R2)))

        out[12] = hat(state).toByte()

        // L2/R2 bits are masked out: on this controller they exist only as analog triggers.
        val buttons = state.buttons and XboxBle.BUTTON_MASK
        out[13] = (buttons and 0xFF).toByte()
        out[14] = ((buttons shr 8) and 0xFF).toByte()
        out[15] = 0
    }

    private fun axis(v: Float): Int = (32768f + v * 32767f).roundToInt().coerceIn(0, 65535)

    private fun trigger(analog: Float, digital: Boolean): Int =
        if (digital) TRIGGER_MAX else (analog * TRIGGER_MAX).roundToInt().coerceIn(0, TRIGGER_MAX)

    private fun putU16(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v shr 8) and 0xFF).toByte()
    }

    /** 0 = centred; 1 N, 2 NE, 3 E, 4 SE, 5 S, 6 SW, 7 W, 8 NW. Opposite pairs cancel. */
    private fun hat(s: PadState): Int {
        val vertical = (if (s.dpadDown) 1 else 0) - (if (s.dpadUp) 1 else 0) // +1 = down
        val horizontal = (if (s.dpadRight) 1 else 0) - (if (s.dpadLeft) 1 else 0) // +1 = right
        return when {
            vertical < 0 && horizontal == 0 -> 1
            vertical < 0 && horizontal > 0 -> 2
            vertical == 0 && horizontal > 0 -> 3
            vertical > 0 && horizontal > 0 -> 4
            vertical > 0 && horizontal == 0 -> 5
            vertical > 0 && horizontal < 0 -> 6
            vertical == 0 && horizontal < 0 -> 7
            vertical < 0 && horizontal < 0 -> 8
            else -> 0
        }
    }
}
