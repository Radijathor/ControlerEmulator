package com.controleremulator

import com.controleremulator.hid.HidKeys
import com.controleremulator.hid.KeyboardState
import com.controleremulator.hid.PadButton
import com.controleremulator.hid.PadState
import com.controleremulator.keymap.KeyMap
import com.controleremulator.keymap.KeyMapper
import com.controleremulator.keymap.PadInput
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyMapperTest {

    private val mapper = KeyMapper()
    private val out = KeyboardState()
    private val w = HidKeys.letter('W')

    /** A map with nothing bound, so each test binds only what it needs. */
    private fun emptyMap(): KeyMap {
        var m = KeyMap.DEFAULT
        for (i in PadInput.entries) m = m.with(i, HidKeys.NONE)
        return m
    }

    private fun keys(): List<Int> = (0 until out.count).map { out.keyAt(it) }

    private fun run(map: KeyMap, block: PadState.() -> Unit = {}) =
        mapper.map(PadState().apply(block), map, out)

    @Test fun unboundSendsNothing() {
        run(emptyMap()) { setButton(PadButton.A, true); leftY = -1f; dpadUp = true }
        assertEquals(emptyList<Int>(), keys())
        assertEquals(0, out.modifiers)
    }

    @Test fun buttonSendsItsKey() {
        run(emptyMap().with(PadInput.A, HidKeys.SPACE)) { setButton(PadButton.A, true) }
        assertEquals(listOf(HidKeys.SPACE), keys())
    }

    @Test fun modifierSetsBitAndTakesNoSlot() {
        run(emptyMap().with(PadInput.L1, HidKeys.LEFT_SHIFT)) { setButton(PadButton.L1, true) }
        assertEquals(0x02, out.modifiers)
        assertEquals(0, out.count)
    }

    @Test fun stickHysteresis() {
        val map = emptyMap().with(PadInput.LSTICK_UP, w)
        run(map) { leftY = -0.5f }
        assertEquals(listOf(w), keys())
        run(map) { leftY = -0.4f }
        assertEquals(listOf(w), keys())
        run(map) { leftY = -0.3f }
        assertEquals(emptyList<Int>(), keys())
    }

    @Test fun belowPressWithoutPriorPressDoesNothing() {
        run(emptyMap().with(PadInput.LSTICK_UP, w)) { leftY = -0.4f }
        assertEquals(emptyList<Int>(), keys())
    }

    @Test fun diagonalHoldsTwoKeys() {
        run(KeyMap.DEFAULT) { leftX = 0.8f; leftY = -0.8f }
        assertEquals(setOf(w, HidKeys.letter('D')), keys().toSet())
        assertEquals(2, out.count)
    }

    @Test fun sevenKeysKeepFirstSixInInputOrderAndModifierSurvives() {
        var m = emptyMap()
        val order = listOf(
            PadInput.DPAD_UP, PadInput.DPAD_DOWN, PadInput.DPAD_LEFT, PadInput.DPAD_RIGHT,
            PadInput.A, PadInput.B, PadInput.X,
        )
        order.forEachIndexed { i, input -> m = m.with(input, 0x04 + i) }
        m = m.with(PadInput.R3, HidKeys.LEFT_CTRL)
        run(m) {
            setDpad(true, true, true, true)
            setButton(PadButton.A, true)
            setButton(PadButton.B, true)
            setButton(PadButton.X, true)
            setButton(PadButton.THUMB_R, true)
        }
        assertEquals(listOf(4, 5, 6, 7, 8, 9), keys())
        assertEquals(0x01, out.modifiers)
    }

    @Test fun twoInputsOnSameKeyUseOneSlot() {
        val m = emptyMap().with(PadInput.A, HidKeys.SPACE).with(PadInput.B, HidKeys.SPACE)
        run(m) { setButton(PadButton.A, true); setButton(PadButton.B, true) }
        assertEquals(listOf(HidKeys.SPACE), keys())
    }

    @Test fun analogTriggerFiresWithoutDigitalBit() {
        run(emptyMap().with(PadInput.L2, HidKeys.LEFT_CTRL)) { l2 = 1f }
        assertEquals(0x01, out.modifiers)
    }

    @Test fun resetClearsLatches() {
        val map = emptyMap().with(PadInput.LSTICK_UP, w)
        run(map) { leftY = -0.9f }
        mapper.reset()
        run(map) { leftY = -0.4f }
        assertEquals(emptyList<Int>(), keys())
    }
}
