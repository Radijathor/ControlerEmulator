package com.controleremulator.hid

import java.util.UUID

/**
 * The Bluetooth LE Xbox Wireless Controller identity and report format.
 *
 * Proven by the spike on 2026-11-30 (docs/superpowers/specs/2026-11-30-ble-xbox-spike-results.md):
 * with exactly these values, Windows bound its built-in xinputhid driver and
 * XInput read the reports correctly. Change nothing here without re-running
 * that check on hardware.
 *
 * Why it works: over LE the vendor/product IDs come from the PnP ID
 * characteristic of a Device Information Service the app itself serves, and
 * Windows' xinputhid.inf matches
 * `BTHLEDevice\{00001812-...}_Dev_VID&02045e_PID&0b13`.
 */
object XboxBle {

    /**
     * PnP ID (0x2A50) value: vendor ID source 0x02 (USB-IF), VID 0x045E
     * (Microsoft), PID 0x0B13 (Xbox Wireless Controller, Series), version 0x0501.
     * All little-endian.
     */
    val PNP_ID: ByteArray = byteArrayOf(0x02, 0x5E, 0x04, 0x13, 0x0B, 0x01, 0x05)

    const val MANUFACTURER_NAME: String = "Microsoft"

    /** HID Information (0x2A4A): bcdHID 1.11, country 0, flags 0x02 (normally connectable). */
    val HID_INFORMATION: ByteArray = byteArrayOf(0x11, 0x01, 0x00, 0x02)

    /** Input report 1: notified on the input Report characteristic. Data only, no ID byte. */
    const val INPUT_REPORT_ID: Int = 0x01
    const val INPUT_REPORT_SIZE: Int = 16

    /** Output report 3: rumble, written by the host. */
    const val OUTPUT_REPORT_ID: Int = 0x03
    const val OUTPUT_REPORT_SIZE: Int = 8

    /**
     * Input report 2: a standard 8-byte keyboard (modifiers, reserved, six key
     * slots), the same layout as the classic transport's keyboard report. Used
     * only for typing text to the host; it sits at rest otherwise.
     *
     * It lives in a second top-level collection appended after the untouched
     * Xbox descriptor, so xinputhid keeps the gamepad and Windows' own keyboard
     * driver can take the keyboard collection. Added 2026-11-30; whether
     * xinputhid tolerates the extra collection was verified on hardware before
     * relying on it (see docs/superpowers/specs/2026-11-30-xbox-mode-design.md).
     */
    const val KEYBOARD_REPORT_ID: Int = 0x02
    const val KEYBOARD_REPORT_SIZE: Int = 8

    /** Size of the original Xbox Series descriptor, before the keyboard collection. */
    const val XBOX_DESCRIPTOR_SIZE: Int = 283

    /** Report Reference descriptor (0x2908) type values. */
    const val REPORT_TYPE_INPUT: Int = 0x01
    const val REPORT_TYPE_OUTPUT: Int = 0x02

    /**
     * Input report 1 layout (16 bytes, little-endian):
     *
     *   0-1   left stick X     u16, 0..65535, centre 32768, larger = right
     *   2-3   left stick Y     u16, centre 32768, larger = DOWN (HID convention;
     *                           xinputhid flips it for XInput)
     *   4-5   right stick X    (HID Z)
     *   6-7   right stick Y    (HID Rz), larger = down
     *   8-9   left trigger     10 bits, 0..1023 (Brake), top 6 bits 0
     *   10-11 right trigger    10 bits, 0..1023 (Accelerator)
     *   12    hat              low nibble: 0 = centred (null), 1 N, 2 NE, 3 E,
     *                           4 SE, 5 S, 6 SW, 7 W, 8 NW; high nibble 0
     *   13-14 buttons          bit n = button n+1, 15 bits, bit 15 padding.
     *                           Same bit positions as [PadButton]: A 0, B 1, X 3,
     *                           Y 4, LB 6, RB 7, View 10, Menu 11, Xbox 12,
     *                           LS 13, RS 14. Bits 2, 5, 8, 9 are not buttons
     *                           on this controller and must be 0 (L2/R2 are the
     *                           analog triggers only).
     *   15    bit 0 Share (Consumer Record), bits 1-7 padding
     *
     * Bit count: 4*16 + 2*16 + 8 + 16 + 8 = 128 = 16 bytes.
     */
    const val BUTTON_MASK: Int = 0x7FFF and
        (1 shl 2).inv() and (1 shl 5).inv() and (1 shl PadButton.L2).inv() and (1 shl PadButton.R2).inv()

    /**
     * Output report 3 layout (8 bytes), as the host writes it:
     *
     *   0  enable mask (low 4 bits): which actuators the magnitudes apply to
     *   1  left trigger motor magnitude, 0..100
     *   2  right trigger motor magnitude, 0..100
     *   3  left (strong) motor magnitude, 0..100
     *   4  right (weak) motor magnitude, 0..100
     *   5  duration, 10 ms units (0xFF ≈ "until told otherwise" in practice)
     *   6  start delay, 10 ms units
     *   7  loop count
     *
     * The magnitude order is the xpadneo project's reading; the phone only uses
     * the largest magnitude, so a swapped order would not change behaviour.
     */
    const val RUMBLE_MAX_MAGNITUDE: Int = 100

    // ---- GATT UUIDs -------------------------------------------------------------

    private fun uuid16(v: Int): UUID = UUID.fromString(String.format("%08x-0000-1000-8000-00805f9b34fb", v))

    val DEVICE_INFORMATION_SERVICE: UUID = uuid16(0x180A)
    val PNP_ID_CHAR: UUID = uuid16(0x2A50)
    val MANUFACTURER_NAME_CHAR: UUID = uuid16(0x2A29)
    val BATTERY_SERVICE: UUID = uuid16(0x180F)
    val BATTERY_LEVEL_CHAR: UUID = uuid16(0x2A19)
    val HID_SERVICE: UUID = uuid16(0x1812)
    val HID_INFORMATION_CHAR: UUID = uuid16(0x2A4A)
    val REPORT_MAP_CHAR: UUID = uuid16(0x2A4B)
    val HID_CONTROL_POINT_CHAR: UUID = uuid16(0x2A4C)
    val REPORT_CHAR: UUID = uuid16(0x2A4D)
    val PROTOCOL_MODE_CHAR: UUID = uuid16(0x2A4E)
    val CCCD: UUID = uuid16(0x2902)
    val REPORT_REFERENCE: UUID = uuid16(0x2908)

    /**
     * The Report Map: the Xbox Wireless Controller (Series, 045E:0B13) report
     * descriptor, 283 bytes as captured by the xpadneo project
     * (docs/descriptors/xbxs.md), followed by a keyboard collection (report 2).
     * Lazy rather than a big property initialiser, for the same D8 reason as
     * [HidDescriptor].
     */
    val REPORT_MAP: ByteArray get() = reportMap

    private val reportMap: ByteArray by lazy { hex(DESCRIPTOR_HEX + " " + KEYBOARD_HEX) }

    /**
     * Keyboard top-level collection, report ID 2. Byte-for-byte the same items
     * as the classic descriptor's keyboard ([HidDescriptor]): 8 modifier bits,
     * a reserved byte, six usage slots 0..0x65. No LED output report, so the
     * host never sends Caps/Num Lock writes.
     */
    private const val KEYBOARD_HEX: String =
        "05 01 09 06 a1 01 85 02 " +   // Generic Desktop, Keyboard, Application, Report ID 2
        "05 07 19 e0 29 e7 15 00 25 01 75 01 95 08 81 02 " + // modifiers
        "75 08 95 01 81 01 " +          // reserved byte
        "05 07 19 00 29 65 15 00 25 65 75 08 95 06 81 00 " + // six key slots
        "c0"

    private const val DESCRIPTOR_HEX: String =
        "05 01 09 05 a1 01 85 01 09 01 a1 00 09 30 09 31 15 00 27 ff " +
        "ff 00 00 95 02 75 10 81 02 c0 09 01 a1 00 09 32 09 35 15 00 " +
        "27 ff ff 00 00 95 02 75 10 81 02 c0 05 02 09 c5 15 00 26 ff " +
        "03 95 01 75 0a 81 02 15 00 25 00 75 06 95 01 81 03 05 02 09 " +
        "c4 15 00 26 ff 03 95 01 75 0a 81 02 15 00 25 00 75 06 95 01 " +
        "81 03 05 01 09 39 15 01 25 08 35 00 46 3b 01 66 14 00 75 04 " +
        "95 01 81 42 75 04 95 01 15 00 25 00 35 00 45 00 65 00 81 03 " +
        "05 09 19 01 29 0f 15 00 25 01 75 01 95 0f 81 02 15 00 25 00 " +
        "75 01 95 01 81 03 05 0c 0a b2 00 15 00 25 01 95 01 75 01 81 " +
        "02 15 00 25 00 75 07 95 01 81 03 05 0f 09 21 85 03 a1 02 09 " +
        "97 15 00 25 01 75 04 95 01 91 02 15 00 25 00 75 04 95 01 91 " +
        "03 09 70 15 00 25 64 75 08 95 04 91 02 09 50 66 01 10 55 0e " +
        "15 00 26 ff 00 75 08 95 01 91 02 09 a7 15 00 26 ff 00 75 08 " +
        "95 01 91 02 65 00 55 00 09 7c 15 00 26 ff 00 75 08 95 01 91 " +
        "02 c0 c0"

    private fun hex(s: String): ByteArray {
        val parts = s.trim().split(' ')
        val out = ByteArray(parts.size)
        for (i in parts.indices) out[i] = parts[i].toInt(16).toByte()
        return out
    }
}
