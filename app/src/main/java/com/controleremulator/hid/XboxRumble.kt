package com.controleremulator.hid

/** What the host asked the phone's single vibrator to do. */
data class Rumble(val amplitude: Float, val durationMs: Long)

/** Parses the host's 8-byte rumble output report (layout in [XboxBle]). */
object XboxRumble {

    /** 0 and 0xFF both mean "until told otherwise" in practice; cap it so a lost stop cannot buzz forever. */
    private const val OPEN_ENDED_MS = 2550L

    fun parse(data: ByteArray): Rumble? {
        // Defensive, like the bridge heartbeat: some stacks hand over the report with its ID attached.
        val offset = when (data.size) {
            XboxBle.OUTPUT_REPORT_SIZE -> 0
            XboxBle.OUTPUT_REPORT_SIZE + 1 ->
                if (data[0].toInt() == XboxBle.OUTPUT_REPORT_ID) 1 else return null
            else -> return null
        }

        val enable = (data[offset].toInt() and 0xFF) and 0x0F
        var magnitude = 0
        if (enable != 0) {
            for (i in 1..4) {
                val m = data[offset + i].toInt() and 0xFF
                if (m > magnitude) magnitude = m
            }
        }
        val amplitude = minOf(magnitude, XboxBle.RUMBLE_MAX_MAGNITUDE).toFloat() / XboxBle.RUMBLE_MAX_MAGNITUDE

        val raw = data[offset + 5].toInt() and 0xFF
        val duration = if (raw == 0 || raw == 0xFF) OPEN_ENDED_MS else raw * 10L
        return Rumble(amplitude, duration)
    }
}
