package com.controleremulator.hid

/**
 * The HID report descriptor: the only thing that tells the host what this
 * device is. The identity cannot be spoofed (the SDP record has no vendor or
 * product ID), so the host applies its generic HID gamepad mapping, and every
 * choice below is a guess about what that mapping does.
 *
 * VERIFIED 2026-11-30 on Windows 11 (DirectInput, joy.cpl) against a Galaxy
 * S23 running this app:
 *  - Button n arrives as joystick button n, so the [PadButton] bit layout maps
 *    straight through: A=1, B=2, X=4, Y=5, L1=7, R1=8, L2=9, R2=10, Select=11,
 *    Start=12, Home=13, L3=14, R3=15. The deliberate gaps at 3 and 6 stay dark,
 *    which is what keeps A/B/X/Y aligned with BTN_SOUTH/EAST/NORTH/WEST.
 *  - Windows enumerates the phone as a HID-compliant game controller, as a
 *    child of the Bluetooth HID service (UUID 0x1124). The phone's Bluetooth
 *    class of device still says "phone", so Settings files the *container*
 *    under Other devices with a phone icon. That is cosmetic. Do not read it
 *    as a failure; check for the HID child instead.
 *
 *  - Both sticks (X/Y and Z/Rz), both analog triggers on the Simulation
 *    Controls page (Brake/Accelerator), and the hat switch all register. So
 *    every axis choice in this descriptor survived contact with a real host,
 *    including the two that looked most likely to fail: Simulation Controls
 *    for the triggers, which a host may instead read as driving pedals, and
 *    Z/Rz for the right stick rather than Rx/Ry.
 *
 * STILL UNVERIFIED:
 *  - All of the above on a non-Windows host. Android, Linux and the various TV
 *    boxes each apply their own generic mapping, and nothing here guarantees
 *    they agree with DirectInput. The Linux-style numbering this layout is
 *    built around (BTN_SOUTH + n - 1) makes agreement likely, not certain.
 *  - Whether a host that reads Brake/Accelerator as pedals exists in practice.
 *    The digital L2/R2 buttons (9, 10) remain the safety net either way, and
 *    Settings can turn them off if a game double-counts a trigger pull.
 *
 * Wire layout of the input report (10 bytes including the report ID; the 9 data
 * bytes are what Android's sendReport takes, because the stack prepends the ID):
 *
 *   byte 0   report ID 0x01
 *   byte 1   X   (left stick X)    0..255, centre 128
 *   byte 2   Y   (left stick Y)    0..255, centre 128
 *   byte 3   Z   (right stick X)   0..255, centre 128
 *   byte 4   Rz  (right stick Y)   0..255, centre 128
 *   byte 5   Brake       (L2)      0..255, rest 0
 *   byte 6   Accelerator (R2)      0..255, rest 0
 *   byte 7   low nibble hat (0=N .. 7=NW, 0xF = centred), high nibble padding
 *   byte 8   buttons 1..8,  bit 0 = button 1
 *   byte 9   buttons 9..15, bit 7 = padding
 *
 * Bit count check: 4*8 + 2*8 + 4 + 4 + 15 + 1 = 72 bits = 9 bytes.
 * [HidReportEncoder] must stay in lock-step with this table.
 */
object HidDescriptor {

    /**
     * Bumped whenever the descriptor's bytes change. Hosts cache the descriptor
     * when they pair, so a host that paired against an older version keeps using
     * the old layout until it is unpaired and paired again. The app compares
     * this against what it last told the user about.
     *
     *  1: gamepad only.
     *  2: gamepad (report 1) plus keyboard (report 2).
     *  3: plus the PC bridge channel (report 3, vendor-defined, input + output).
     */
    const val VERSION: Int = 3

    /** The gamepad report. */
    const val REPORT_ID: Int = 0x01

    /** Report size on the wire including the ID byte. */
    const val REPORT_SIZE_WITH_ID: Int = 10

    /** Size of the data without the ID byte, which is what sendReport takes. */
    const val REPORT_SIZE: Int = 9

    /**
     * The keyboard report, a standard 8-byte keyboard layout behind its own ID:
     *
     *   byte 0   modifier bits: 0 LCtrl, 1 LShift, 2 LAlt, 3 LGUI,
     *                           4 RCtrl, 5 RShift, 6 RAlt, 7 RGUI
     *   byte 1   reserved, always 0
     *   byte 2-7 up to six held key usages (page 0x07), 0 = empty slot
     *
     * Bit count check: 8 + 8 + 6*8 = 64 bits = 8 bytes.
     *
     * Composite rather than a separate keyboard-only descriptor on purpose:
     * switching between gamepad and keyboard output must not require re-pairing,
     * and it would if the descriptor changed with the mode.
     */
    const val KEYBOARD_REPORT_ID: Int = 0x02

    /** Keyboard data without the ID byte. */
    const val KEYBOARD_REPORT_SIZE: Int = 8

    /** Highest key usage the keyboard collection declares; [HidKeys] must stay at or below it. */
    const val KEYBOARD_MAX_USAGE: Int = 0x65

    /**
     * The PC bridge channel: a vendor-defined collection that games and Steam
     * ignore (it does not claim to be a gamepad), read by the Windows bridge
     * app, which turns it into a virtual Xbox pad. See
     * docs/superpowers/specs/2026-11-30-pc-bridge-design.md for the protocol.
     *
     * Input report 3 (device to host): exactly the gamepad payload, the same 9
     *   bytes [HidReportEncoder.payload] produces, so the bridge decodes it with
     *   the gamepad table at the top of this file.
     * Output report 3 (host to device): 1 byte, the bridge's heartbeat.
     *   [BRIDGE_HEARTBEAT] means "a bridge is running and reading report 3".
     *
     * While heartbeats keep arriving the phone sends input on report 3 and holds
     * the gamepad at rest, so an XInput-only game sees just the bridge's virtual
     * pad. When they stop, the phone returns to plain gamepad output.
     */
    const val BRIDGE_REPORT_ID: Int = 0x03

    /** Report 3 input data without the ID byte: same layout and size as the gamepad report. */
    const val BRIDGE_INPUT_SIZE: Int = REPORT_SIZE

    /** Report 3 output data without the ID byte. */
    const val BRIDGE_OUTPUT_SIZE: Int = 1

    /** Output byte value meaning "bridge alive". Anything else is ignored. */
    const val BRIDGE_HEARTBEAT: Int = 0x01

    /**
     * Vendor usage page and usage the bridge matches on. Matching on these, not
     * on vendor/product IDs, is deliberate: the IDs come from the phone's
     * Bluetooth stack and differ per phone model, these do not. 0xFF43 is an
     * arbitrary vendor page ('C' for Controller), unlikely to collide.
     */
    const val BRIDGE_USAGE_PAGE: Int = 0xFF43
    const val BRIDGE_USAGE: Int = 0x01

    /**
     * The descriptor items.
     *
     * A function rather than a property on purpose. As a property, both this
     * array literal and the byte conversion below ended up inlined into the
     * object's static initializer, and D8 rejected the result with an invalid
     * stack map table ("unexpected read of missing local"). Keeping the literal
     * and the conversion loop in their own methods leaves `<clinit>` trivial.
     */
    private fun items(): IntArray = intArrayOf(
        0x05, 0x01,             // Usage Page (Generic Desktop)
        0x09, 0x05,             // Usage (Game Pad)
        0xA1, 0x01,             // Collection (Application)
        0x85, REPORT_ID,        //   Report ID (1)

        // ---- Four 8-bit axes: X, Y, Z, Rz -------------------------------
        0x05, 0x01,             //   Usage Page (Generic Desktop)
        0x09, 0x30,             //   Usage (X)    left stick X
        0x09, 0x31,             //   Usage (Y)    left stick Y
        0x09, 0x32,             //   Usage (Z)    right stick X
        0x09, 0x35,             //   Usage (Rz)   right stick Y
        0x15, 0x00,             //   Logical Minimum (0)
        0x26, 0xFF, 0x00,       //   Logical Maximum (255)  2-byte form: 0xFF as one byte would read as -1
        0x75, 0x08,             //   Report Size (8)
        0x95, 0x04,             //   Report Count (4)
        0x81, 0x02,             //   Input (Data, Variable, Absolute)

        // ---- Two 8-bit analog triggers: Brake, Accelerator --------------
        0x05, 0x02,             //   Usage Page (Simulation Controls)
        0x09, 0xC5,             //   Usage (Brake)        L2
        0x09, 0xC4,             //   Usage (Accelerator)  R2
        0x15, 0x00,             //   Logical Minimum (0)
        0x26, 0xFF, 0x00,       //   Logical Maximum (255)
        0x75, 0x08,             //   Report Size (8)
        0x95, 0x02,             //   Report Count (2)
        0x81, 0x02,             //   Input (Data, Variable, Absolute)

        // ---- Hat switch, 4 bits, null state when centred ----------------
        0x05, 0x01,             //   Usage Page (Generic Desktop)
        0x09, 0x39,             //   Usage (Hat switch)
        0x15, 0x00,             //   Logical Minimum (0)
        0x25, 0x07,             //   Logical Maximum (7)
        0x35, 0x00,             //   Physical Minimum (0)
        0x46, 0x3B, 0x01,       //   Physical Maximum (315)
        0x65, 0x14,             //   Unit (English Rotation, degrees)
        0x75, 0x04,             //   Report Size (4)
        0x95, 0x01,             //   Report Count (1)
        0x81, 0x42,             //   Input (Data, Variable, Absolute, Null state): values outside 0..7 mean centred
        0x65, 0x00,             //   Unit (None)   reset so the unit does not leak onto later items

        // ---- 4 bits of padding to finish the hat byte -------------------
        0x75, 0x04,             //   Report Size (4)
        0x95, 0x01,             //   Report Count (1)
        0x81, 0x03,             //   Input (Constant, Variable, Absolute)

        // ---- 15 buttons --------------------------------------------------
        0x05, 0x09,             //   Usage Page (Button)
        0x19, 0x01,             //   Usage Minimum (Button 1)
        0x29, 0x0F,             //   Usage Maximum (Button 15)
        0x15, 0x00,             //   Logical Minimum (0)
        0x25, 0x01,             //   Logical Maximum (1)
        0x75, 0x01,             //   Report Size (1)
        0x95, 0x0F,             //   Report Count (15)
        0x81, 0x02,             //   Input (Data, Variable, Absolute)

        // ---- 1 bit of padding to finish the last byte -------------------
        0x75, 0x01,             //   Report Size (1)
        0x95, 0x01,             //   Report Count (1)
        0x81, 0x03,             //   Input (Constant, Variable, Absolute)

        0xC0,                   // End Collection

        // ================= Keyboard: second top-level collection ===========
        // A separate application collection, so hosts enumerate it as its own
        // keyboard device alongside the gamepad rather than merging the two.
        0x05, 0x01,             // Usage Page (Generic Desktop)
        0x09, 0x06,             // Usage (Keyboard)
        0xA1, 0x01,             // Collection (Application)
        0x85, KEYBOARD_REPORT_ID, //   Report ID (2)

        // ---- 8 modifier bits ----------------------------------------------
        0x05, 0x07,             //   Usage Page (Keyboard/Keypad)
        0x19, 0xE0,             //   Usage Minimum (Left Control)
        0x29, 0xE7,             //   Usage Maximum (Right GUI)
        0x15, 0x00,             //   Logical Minimum (0)
        0x25, 0x01,             //   Logical Maximum (1)
        0x75, 0x01,             //   Report Size (1)
        0x95, 0x08,             //   Report Count (8)
        0x81, 0x02,             //   Input (Data, Variable, Absolute)

        // ---- reserved byte -------------------------------------------------
        0x75, 0x08,             //   Report Size (8)
        0x95, 0x01,             //   Report Count (1)
        0x81, 0x01,             //   Input (Constant)

        // ---- six key slots, array of usages ----------------------------------
        0x05, 0x07,             //   Usage Page (Keyboard/Keypad)
        0x19, 0x00,             //   Usage Minimum (0)
        0x29, KEYBOARD_MAX_USAGE, // Usage Maximum (0x65)
        0x15, 0x00,             //   Logical Minimum (0)
        0x25, KEYBOARD_MAX_USAGE, // Logical Maximum (0x65): positive as one byte, so the short form is safe
        0x75, 0x08,             //   Report Size (8)
        0x95, 0x06,             //   Report Count (6)
        0x81, 0x00,             //   Input (Data, Array, Absolute)

        // No LED output report on purpose: without one the host never sends
        // SET_REPORT for Caps/Num Lock, so there is nothing to answer.

        0xC0,                   // End Collection

        // ================= PC bridge: third top-level collection ===========
        // Vendor-defined, so Windows exposes it as a "HID-compliant
        // vendor-defined device" that no game or launcher treats as a controller.
        0x06, 0x43, 0xFF,       // Usage Page (Vendor 0xFF43)    2-byte form, little-endian
        0x09, BRIDGE_USAGE,     // Usage (0x01)
        0xA1, 0x01,             // Collection (Application)
        0x85, BRIDGE_REPORT_ID, //   Report ID (3)

        // ---- input: 9 opaque bytes, the gamepad payload ------------------
        0x09, 0x02,             //   Usage (0x02)
        0x15, 0x00,             //   Logical Minimum (0)
        0x26, 0xFF, 0x00,       //   Logical Maximum (255)
        0x75, 0x08,             //   Report Size (8)
        0x95, BRIDGE_INPUT_SIZE, //  Report Count (9)
        0x81, 0x02,             //   Input (Data, Variable, Absolute)

        // ---- output: 1 byte, the bridge heartbeat --------------------------
        0x09, 0x03,             //   Usage (0x03)
        0x15, 0x00,             //   Logical Minimum (0)
        0x26, 0xFF, 0x00,       //   Logical Maximum (255)
        0x75, 0x08,             //   Report Size (8)
        0x95, BRIDGE_OUTPUT_SIZE, // Report Count (1)
        0x91, 0x02,             //   Output (Data, Variable, Absolute)

        0xC0,                   // End Collection
    )

    /** The descriptor bytes. Do not mutate. */
    @JvmField
    val BYTES: ByteArray = pack(items())

    /** Explicit loop in its own method; see the note on [items]. */
    private fun pack(values: IntArray): ByteArray {
        val out = ByteArray(values.size)
        for (i in values.indices) out[i] = values[i].toByte()
        return out
    }
}
