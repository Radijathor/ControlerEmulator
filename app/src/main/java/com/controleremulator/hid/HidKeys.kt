package com.controleremulator.hid

/**
 * The keyboard keys keyboard mode can send: HID usage IDs from the
 * Keyboard/Keypad page (0x07), with the names the binding screen shows.
 *
 * Usages are physical key *positions*, not characters. 0x04 is the key printed
 * A on a US keyboard, and the host's keyboard layout decides what it types.
 * For games that is the right model, because games bind physical keys too.
 *
 * Every non-modifier usage here must be at or below
 * [HidDescriptor.KEYBOARD_MAX_USAGE], or the host will treat it as out of range
 * and drop it. A unit test enforces that.
 */
object HidKeys {

    /** An unbound input. Also the value of an empty key slot in the report. */
    const val NONE: Int = 0

    // Named constants for the keys the defaults and tests refer to.
    const val ENTER: Int = 0x28
    const val ESCAPE: Int = 0x29
    const val BACKSPACE: Int = 0x2A
    const val TAB: Int = 0x2B
    const val SPACE: Int = 0x2C
    const val RIGHT: Int = 0x4F
    const val LEFT: Int = 0x50
    const val DOWN: Int = 0x51
    const val UP: Int = 0x52

    const val LEFT_CTRL: Int = 0xE0
    const val LEFT_SHIFT: Int = 0xE1
    const val LEFT_ALT: Int = 0xE2
    const val LEFT_GUI: Int = 0xE3
    const val RIGHT_CTRL: Int = 0xE4
    const val RIGHT_SHIFT: Int = 0xE5
    const val RIGHT_ALT: Int = 0xE6
    const val RIGHT_GUI: Int = 0xE7

    /** Usage of a letter key, 'A'..'Z'. */
    fun letter(c: Char): Int {
        val u = c.uppercaseChar()
        require(u in 'A'..'Z') { "not a letter: $c" }
        return 0x04 + (u - 'A')
    }

    /** Usage of a top-row digit key, '0'..'9'. Note 0 comes after 9 on the page. */
    fun digit(c: Char): Int {
        require(c in '0'..'9') { "not a digit: $c" }
        return if (c == '0') 0x27 else 0x1E + (c - '1')
    }

    /**
     * Modifiers do not take a key slot: they travel as bits in byte 0 of the
     * report, bit n for usage 0xE0 + n.
     */
    fun isModifier(usage: Int): Boolean = usage in LEFT_CTRL..RIGHT_GUI

    fun modifierBit(usage: Int): Int {
        require(isModifier(usage)) { "not a modifier: 0x%02X".format(usage) }
        return 1 shl (usage - LEFT_CTRL)
    }

    /** Sections of the key picker, in the order it shows them. */
    enum class Group(val label: String) {
        COMMON("Common"),
        LETTERS("Letters"),
        NUMBERS("Numbers"),
        NAVIGATION("Arrows and navigation"),
        MODIFIERS("Shift, Ctrl, Alt"),
        FUNCTION("Function keys"),
        SYMBOLS("Symbols"),
        KEYPAD("Numeric keypad"),
    }

    data class Key(val usage: Int, val label: String, val group: Group)

    /** Every sendable key, grouped and in display order. */
    val ALL: List<Key> = buildList {
        fun add(usage: Int, label: String, group: Group) = add(Key(usage, label, group))

        add(SPACE, "Space", Group.COMMON)
        add(ENTER, "Enter", Group.COMMON)
        add(ESCAPE, "Esc", Group.COMMON)
        add(TAB, "Tab", Group.COMMON)
        add(BACKSPACE, "Backspace", Group.COMMON)
        add(0x39, "Caps Lock", Group.COMMON)

        for (c in 'A'..'Z') add(letter(c), c.toString(), Group.LETTERS)

        for (c in "1234567890") add(digit(c), c.toString(), Group.NUMBERS)

        add(UP, "Up arrow", Group.NAVIGATION)
        add(DOWN, "Down arrow", Group.NAVIGATION)
        add(LEFT, "Left arrow", Group.NAVIGATION)
        add(RIGHT, "Right arrow", Group.NAVIGATION)
        add(0x4A, "Home", Group.NAVIGATION)
        add(0x4D, "End", Group.NAVIGATION)
        add(0x4B, "Page Up", Group.NAVIGATION)
        add(0x4E, "Page Down", Group.NAVIGATION)
        add(0x49, "Insert", Group.NAVIGATION)
        add(0x4C, "Delete", Group.NAVIGATION)

        add(LEFT_SHIFT, "Left Shift", Group.MODIFIERS)
        add(LEFT_CTRL, "Left Ctrl", Group.MODIFIERS)
        add(LEFT_ALT, "Left Alt", Group.MODIFIERS)
        add(RIGHT_SHIFT, "Right Shift", Group.MODIFIERS)
        add(RIGHT_CTRL, "Right Ctrl", Group.MODIFIERS)
        add(RIGHT_ALT, "Right Alt", Group.MODIFIERS)
        add(LEFT_GUI, "Windows / Command", Group.MODIFIERS)

        for (n in 1..12) add(0x3A + n - 1, "F$n", Group.FUNCTION)
        add(0x46, "Print Screen", Group.FUNCTION)
        add(0x47, "Scroll Lock", Group.FUNCTION)
        add(0x48, "Pause", Group.FUNCTION)

        add(0x2D, "-", Group.SYMBOLS)
        add(0x2E, "=", Group.SYMBOLS)
        add(0x2F, "[", Group.SYMBOLS)
        add(0x30, "]", Group.SYMBOLS)
        add(0x31, "\\", Group.SYMBOLS)
        add(0x33, ";", Group.SYMBOLS)
        add(0x34, "'", Group.SYMBOLS)
        add(0x35, "`", Group.SYMBOLS)
        add(0x36, ",", Group.SYMBOLS)
        add(0x37, ".", Group.SYMBOLS)
        add(0x38, "/", Group.SYMBOLS)

        add(0x53, "Num Lock", Group.KEYPAD)
        for (n in 1..9) add(0x59 + n - 1, "Keypad $n", Group.KEYPAD)
        add(0x62, "Keypad 0", Group.KEYPAD)
        add(0x63, "Keypad .", Group.KEYPAD)
        add(0x58, "Keypad Enter", Group.KEYPAD)
        add(0x57, "Keypad +", Group.KEYPAD)
        add(0x56, "Keypad -", Group.KEYPAD)
        add(0x55, "Keypad *", Group.KEYPAD)
        add(0x54, "Keypad /", Group.KEYPAD)
    }

    private val byUsage: Map<Int, Key> = ALL.associateBy { it.usage }

    /** True for [NONE] and for every usage in [ALL]. Anything else must not be sent. */
    fun isKnown(usage: Int): Boolean = usage == NONE || usage in byUsage

    /** Display name; "None" when unbound. */
    fun label(usage: Int): String = when (usage) {
        NONE -> "None"
        else -> byUsage[usage]?.label ?: "0x%02X".format(usage)
    }

    fun inGroup(group: Group): List<Key> = ALL.filter { it.group == group }
}
