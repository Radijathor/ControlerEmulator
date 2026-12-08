package com.controleremulator.hid

/**
 * Button bit positions inside [PadState.buttons].
 *
 * These are zero-based bit indices. HID button numbers are one higher, so bit 0
 * is HID button 1. The ordering follows what the Linux HID generic driver is
 * expected to do with a Game Pad collection, mapping button *n* to
 * `BTN_SOUTH + n - 1`:
 *
 *     1 A   2 B   3 C(unused)   4 X   5 Y   6 Z(unused)   7 L1   8 R1
 *     9 L2  10 R2  11 Select   12 Start  13 Mode  14 ThumbL  15 ThumbR
 *
 * Beware the Linux naming trap: `BTN_NORTH` is the legacy alias of `BTN_X` and
 * `BTN_WEST` of `BTN_Y`, which is the opposite of both the compass names and of
 * where X and Y physically sit on an Xbox pad. The constants below are named for
 * the label the user sees and the key event the host should report, not for the
 * compass direction.
 *
 * This mapping is an assumption until it has been checked against a real
 * receiving device with a key-event logger. If it turns out wrong, this is the
 * only place that needs to change.
 */
object PadButton {
    const val A = 0
    const val B = 1
    // bit 2 is BTN_C, deliberately never set
    const val X = 3
    const val Y = 4
    // bit 5 is BTN_Z, deliberately never set
    const val L1 = 6
    const val R1 = 7
    const val L2 = 8
    const val R2 = 9
    const val SELECT = 10
    const val START = 11
    const val MODE = 12
    const val THUMB_L = 13
    const val THUMB_R = 14

    const val COUNT = 15

    /** Bits the app never sets, kept so the descriptor stays conventional. */
    const val UNUSED_MASK = (1 shl 2) or (1 shl 5)

    fun nameOf(bit: Int): String = when (bit) {
        A -> "A"
        B -> "B"
        X -> "X"
        Y -> "Y"
        L1 -> "L1"
        R1 -> "R1"
        L2 -> "L2"
        R2 -> "R2"
        SELECT -> "Select"
        START -> "Start"
        MODE -> "Home"
        THUMB_L -> "LS"
        THUMB_R -> "RS"
        else -> "?"
    }
}

/**
 * One instant of controller input: the seam between the touch layer and the
 * transport.
 *
 * The touch layer writes into this and never sends anything itself; the
 * transport reads it and turns it into bytes. Deliberately mutable and
 * allocation-free, because it is written on every touch event and read on every
 * tick, and it is the hottest object in the app.
 *
 * Axis convention: sticks are -1..1 with **y positive meaning down**, matching
 * Android screen coordinates so the touch layer does not have to think about it.
 * The encoder is the single place that flips to HID's convention.
 *
 * Not thread-safe by design. The touch layer writes from the UI thread; the
 * sender thread takes a snapshot with [copyFrom] under the transport's own lock.
 */
class PadState {

    var leftX: Float = 0f
    var leftY: Float = 0f
    var rightX: Float = 0f
    var rightY: Float = 0f

    /** Analog triggers, 0..1, resting at 0. */
    var l2: Float = 0f
    var r2: Float = 0f

    var dpadUp: Boolean = false
    var dpadDown: Boolean = false
    var dpadLeft: Boolean = false
    var dpadRight: Boolean = false

    /** Bit mask indexed by the [PadButton] constants. */
    var buttons: Int = 0

    fun setButton(bit: Int, pressed: Boolean) {
        buttons = if (pressed) buttons or (1 shl bit) else buttons and (1 shl bit).inv()
    }

    fun isButton(bit: Int): Boolean = (buttons and (1 shl bit)) != 0

    fun setDpad(up: Boolean, down: Boolean, left: Boolean, right: Boolean) {
        dpadUp = up
        dpadDown = down
        dpadLeft = left
        dpadRight = right
    }

    fun copyFrom(other: PadState) {
        leftX = other.leftX
        leftY = other.leftY
        rightX = other.rightX
        rightY = other.rightY
        l2 = other.l2
        r2 = other.r2
        dpadUp = other.dpadUp
        dpadDown = other.dpadDown
        dpadLeft = other.dpadLeft
        dpadRight = other.dpadRight
        buttons = other.buttons
    }

    /** Returns everything to rest. Used on release, pause and disconnect. */
    fun reset() {
        leftX = 0f
        leftY = 0f
        rightX = 0f
        rightY = 0f
        l2 = 0f
        r2 = 0f
        dpadUp = false
        dpadDown = false
        dpadLeft = false
        dpadRight = false
        buttons = 0
    }

    /**
     * True when the digital portion differs. The transport uses this to send
     * immediately on a button edge instead of waiting for the next tick, because
     * button latency is far more noticeable than stick latency.
     */
    fun digitalDiffers(other: PadState): Boolean =
        buttons != other.buttons ||
            dpadUp != other.dpadUp ||
            dpadDown != other.dpadDown ||
            dpadLeft != other.dpadLeft ||
            dpadRight != other.dpadRight
}
