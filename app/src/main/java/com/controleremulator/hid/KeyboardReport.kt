package com.controleremulator.hid

/**
 * The keys held at one instant: modifier bits plus up to six key usages.
 *
 * Fixed storage and no allocation, because the sender thread fills one of these
 * every 10 ms.
 */
class KeyboardState {

    /** Bit n is usage 0xE0 + n; see [HidKeys.modifierBit]. */
    var modifiers: Int = 0

    private val keys = IntArray(SLOTS)

    var count: Int = 0
        private set

    fun keyAt(index: Int): Int = if (index in 0 until count) keys[index] else HidKeys.NONE

    fun clear() {
        modifiers = 0
        count = 0
        keys.fill(0)
    }

    /**
     * Adds a non-modifier key. False when nothing was added: unbound, already
     * held, or all six slots taken. The caller decides priority by call order.
     */
    fun add(usage: Int): Boolean {
        if (usage == HidKeys.NONE) return false
        for (i in 0 until count) if (keys[i] == usage) return false
        if (count >= SLOTS) return false
        keys[count++] = usage
        return true
    }

    companion object {
        const val SLOTS = 6
    }
}

/** Turns a [KeyboardState] into the keyboard report's data bytes (no report ID). */
object KeyboardReportEncoder {

    /** Writes exactly [HidDescriptor.KEYBOARD_REPORT_SIZE] bytes: modifiers, reserved 0, six slots. */
    fun encode(state: KeyboardState, out: ByteArray) {
        require(out.size >= HidDescriptor.KEYBOARD_REPORT_SIZE) { "buffer too small: ${out.size}" }
        out[0] = state.modifiers.toByte()
        out[1] = 0
        for (i in 0 until KeyboardState.SLOTS) out[2 + i] = state.keyAt(i).toByte()
    }

    fun encode(state: KeyboardState): ByteArray =
        ByteArray(HidDescriptor.KEYBOARD_REPORT_SIZE).also { encode(state, it) }
}
