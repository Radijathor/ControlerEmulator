package com.controleremulator.hid

/** One key press: a usage plus whether LeftShift is held for it. */
data class KeyStroke(val usage: Int, val shift: Boolean)

/**
 * Characters to keystrokes for a US keyboard layout.
 *
 * Typing sends key positions, not characters, so this only produces the right
 * text when the host is also set to a US layout. Anything that needs another
 * layout, or a dead key or IME on the host, returns null rather than guessing.
 */
fun strokeFor(c: Char): KeyStroke? = when (c) {
    in 'a'..'z' -> KeyStroke(HidKeys.letter(c), false)
    in 'A'..'Z' -> KeyStroke(HidKeys.letter(c), true)
    in '0'..'9' -> KeyStroke(HidKeys.digit(c), false)
    ' ' -> KeyStroke(HidKeys.SPACE, false)
    '\n' -> KeyStroke(HidKeys.ENTER, false)
    '\t' -> KeyStroke(HidKeys.TAB, false)
    else -> SYMBOLS[c]
}

// Shifted digit-row symbols reuse the digit usages; the rest are the punctuation keys.
private val SYMBOLS: Map<Char, KeyStroke> = buildMap {
    for ((i, c) in "!@#$%^&*(".withIndex()) put(c, KeyStroke(HidKeys.digit('1' + i), true))
    put(')', KeyStroke(HidKeys.digit('0'), true))
    fun pair(plain: Char, shifted: Char, usage: Int) {
        put(plain, KeyStroke(usage, false))
        put(shifted, KeyStroke(usage, true))
    }
    pair('-', '_', 0x2D)
    pair('=', '+', 0x2E)
    pair('[', '{', 0x2F)
    pair(']', '}', 0x30)
    pair('\\', '|', 0x31)
    pair(';', ':', 0x33)
    pair('\'', '"', 0x34)
    pair('`', '~', 0x35)
    pair(',', '<', 0x36)
    pair('.', '>', 0x37)
    pair('/', '?', 0x38)
}
