package com.controleremulator

import com.controleremulator.hid.HidDescriptor
import com.controleremulator.hid.HidKeys
import com.controleremulator.hid.KeyStroke
import com.controleremulator.hid.strokeFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextToKeysTest {

    @Test fun lowercaseLettersMapToTheirUsagesWithoutShift() {
        for ((i, c) in ('a'..'z').withIndex()) assertEquals(KeyStroke(0x04 + i, false), strokeFor(c))
    }

    @Test fun capitalsUseTheSameUsageWithShift() {
        for ((i, c) in ('A'..'Z').withIndex()) assertEquals(KeyStroke(0x04 + i, true), strokeFor(c))
    }

    @Test fun digitsMapOneToNineThenZero() {
        for ((i, c) in ('1'..'9').withIndex()) assertEquals(KeyStroke(0x1E + i, false), strokeFor(c))
        assertEquals(KeyStroke(0x27, false), strokeFor('0'))
    }

    @Test fun shiftedDigitRowUsesDigitKeysWithShift() {
        val expected = "!@#$%^&*()"
        val digits = "1234567890"
        for (i in expected.indices) assertEquals(KeyStroke(HidKeys.digit(digits[i]), true), strokeFor(expected[i]))
    }

    @Test fun symbolsSample() {
        assertEquals(KeyStroke(0x2D, false), strokeFor('-'))
        assertEquals(KeyStroke(0x2D, true), strokeFor('_'))
        assertEquals(KeyStroke(0x2E, false), strokeFor('='))
        assertEquals(KeyStroke(0x2E, true), strokeFor('+'))
        assertEquals(KeyStroke(0x2F, false), strokeFor('['))
        assertEquals(KeyStroke(0x2F, true), strokeFor('{'))
        assertEquals(KeyStroke(0x30, false), strokeFor(']'))
        assertEquals(KeyStroke(0x30, true), strokeFor('}'))
        assertEquals(KeyStroke(0x31, false), strokeFor('\\'))
        assertEquals(KeyStroke(0x31, true), strokeFor('|'))
        assertEquals(KeyStroke(0x33, false), strokeFor(';'))
        assertEquals(KeyStroke(0x33, true), strokeFor(':'))
        assertEquals(KeyStroke(0x34, false), strokeFor('\''))
        assertEquals(KeyStroke(0x34, true), strokeFor('"'))
        assertEquals(KeyStroke(0x35, false), strokeFor('`'))
        assertEquals(KeyStroke(0x35, true), strokeFor('~'))
        assertEquals(KeyStroke(0x36, false), strokeFor(','))
        assertEquals(KeyStroke(0x36, true), strokeFor('<'))
        assertEquals(KeyStroke(0x37, false), strokeFor('.'))
        assertEquals(KeyStroke(0x37, true), strokeFor('>'))
        assertEquals(KeyStroke(0x38, false), strokeFor('/'))
        assertEquals(KeyStroke(0x38, true), strokeFor('?'))
    }

    @Test fun whitespaceKeys() {
        assertEquals(KeyStroke(HidKeys.SPACE, false), strokeFor(' '))
        assertEquals(KeyStroke(HidKeys.ENTER, false), strokeFor('\n'))
        assertEquals(KeyStroke(HidKeys.TAB, false), strokeFor('\t'))
    }

    @Test fun nonUsCharactersAreNull() {
        assertNull(strokeFor('č')) // c with caron
        assertNull(strokeFor('é')) // e acute
        assertNull(strokeFor("😀"[0])) // emoji high surrogate
        assertNull(strokeFor("😀"[1])) // emoji low surrogate
        assertNull(strokeFor('\r'))
        assertNull(strokeFor('\u0000'))
    }

    @Test fun everyProducedUsageIsWithinTheDescriptorRange() {
        var produced = 0
        for (code in 0..0x7F) {
            val s = strokeFor(code.toChar()) ?: continue
            produced++
            assertTrue("usage 0x%02X for code %d".format(s.usage, code), s.usage in 1..HidDescriptor.KEYBOARD_MAX_USAGE)
        }
        // 26+26+10 alnum, 10 shifted digits... plus punctuation pairs, space, newline, tab.
        assertEquals(26 + 26 + 10 + 9 + 1 + 22 + 3, produced)
    }
}
