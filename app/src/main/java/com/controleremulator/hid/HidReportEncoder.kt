package com.controleremulator.hid

/**
 * Turns a [PadState] into the HID input report described in [HidDescriptor].
 *
 * Pure Kotlin, no Android types, so it is unit-tested on the JVM. Not
 * thread-safe: each thread that encodes needs its own instance, because the
 * output buffers are reused to keep the 100 Hz sender allocation-free.
 */
class HidReportEncoder {

    // Full report including the ID byte.
    private val report = ByteArray(HidDescriptor.REPORT_SIZE_WITH_ID).also {
        it[0] = HidDescriptor.REPORT_ID.toByte()
    }

    // Same bytes without the ID; what BluetoothHidDevice.sendReport expects.
    private val payload = ByteArray(HidDescriptor.REPORT_SIZE)

    /** The 9 data bytes of the most recent [encode], without the report ID. */
    fun payload(): ByteArray = payload

    /**
     * Encodes [state] into the internal buffer and returns it (10 bytes, ID
     * first). The returned array is reused by the next call.
     */
    fun encode(state: PadState): ByteArray {
        report[1] = stickByte(state.leftX)
        report[2] = stickByte(if (INVERT_Y) -state.leftY else state.leftY)
        report[3] = stickByte(state.rightX)
        report[4] = stickByte(if (INVERT_Y) -state.rightY else state.rightY)
        report[5] = triggerByte(state.l2)
        report[6] = triggerByte(state.r2)
        report[7] = hat(state.dpadUp, state.dpadDown, state.dpadLeft, state.dpadRight).toByte()

        // Bits 2 and 5 are descriptor slots for BTN_C / BTN_Z; never set, even if
        // a caller sets them. Bit 15 is the descriptor's padding bit.
        val b = state.buttons and PadButton.UNUSED_MASK.inv() and 0x7FFF
        report[8] = (b and 0xFF).toByte()
        report[9] = ((b shr 8) and 0x7F).toByte()

        System.arraycopy(report, 1, payload, 0, payload.size)
        return report
    }

    companion object {
        /**
         * Whether the Y axes are negated on the way out.
         *
         * PadState is y-down (Android screen convention). The HID Generic Desktop
         * Y axis and Android's own AXIS_Y are also "larger = down", so by default
         * NO inversion is applied: pushing the stick down sends 255. ASSUMPTION:
         * if a host reads pushing down as up, flip this one constant.
         */
        const val INVERT_Y = false

        const val HAT_CENTRED = 0x0F

        /** -1..1 to 0..255, centre 128 (-1 -> 0, 0 -> 128, 1 -> 255). NaN reads as centre. */
        fun stickByte(v: Float): Byte {
            if (v != v) return 128.toByte()
            val c = if (v < -1f) -1f else if (v > 1f) 1f else v
            val i = (c * 127.5f + 128f).toInt()
            return (if (i < 0) 0 else if (i > 255) 255 else i).toByte()
        }

        /** 0..1 to 0..255. NaN reads as released. */
        fun triggerByte(v: Float): Byte {
            if (v != v) return 0
            val c = if (v < 0f) 0f else if (v > 1f) 1f else v
            val i = (c * 255f + 0.5f).toInt()
            return (if (i > 255) 255 else i).toByte()
        }

        /**
         * D-pad to hat value: 0=N 1=NE 2=E 3=SE 4=S 5=SW 6=W 7=NW, 0x0F centred.
         * Opposing directions cancel on their axis, so up+down is centred
         * vertically and up+down+right reads as plain east.
         */
        fun hat(up: Boolean, down: Boolean, left: Boolean, right: Boolean): Int {
            val v = (if (up) 1 else 0) - (if (down) 1 else 0)     // +1 north
            val h = (if (right) 1 else 0) - (if (left) 1 else 0)  // +1 east
            return when (v) {
                1 -> when (h) { 1 -> 1; -1 -> 7; else -> 0 }
                -1 -> when (h) { 1 -> 3; -1 -> 5; else -> 4 }
                else -> when (h) { 1 -> 2; -1 -> 6; else -> HAT_CENTRED }
            }
        }
    }
}
