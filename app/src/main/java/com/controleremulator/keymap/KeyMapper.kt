package com.controleremulator.keymap

import com.controleremulator.hid.HidKeys
import com.controleremulator.hid.KeyboardState
import com.controleremulator.hid.PadButton
import com.controleremulator.hid.PadState

/**
 * Turns pad state into held keys.
 *
 * Stateful only for hysteresis: a stick that hovers around the threshold would
 * otherwise chatter a key on and off. One instance per sender thread; not
 * thread-safe.
 */
class KeyMapper {

    // Latches for analog inputs, indexed by PadInput ordinal.
    private val latched = BooleanArray(PadInput.entries.size)

    fun reset() {
        latched.fill(false)
    }

    fun map(state: PadState, keyMap: KeyMap, out: KeyboardState) {
        // Axis values: PadState has y positive = down, matching the encoder.
        latch(PadInput.LSTICK_UP, -state.leftY)
        latch(PadInput.LSTICK_DOWN, state.leftY)
        latch(PadInput.LSTICK_LEFT, -state.leftX)
        latch(PadInput.LSTICK_RIGHT, state.leftX)
        latch(PadInput.RSTICK_UP, -state.rightY)
        latch(PadInput.RSTICK_DOWN, state.rightY)
        latch(PadInput.RSTICK_LEFT, -state.rightX)
        latch(PadInput.RSTICK_RIGHT, state.rightX)
        // The analog path matters: the digital L2/R2 bits are stripped when the
        // digital-triggers setting is off, but the surface still sets l2/r2.
        latch(PadInput.L2, state.l2)
        latch(PadInput.R2, state.r2)

        out.clear()
        for (input in PadInput.entries) {
            if (!active(input, state)) continue
            val usage = keyMap.usageFor(input)
            if (usage == HidKeys.NONE) continue
            if (HidKeys.isModifier(usage)) out.modifiers = out.modifiers or HidKeys.modifierBit(usage)
            else out.add(usage)
        }
    }

    private fun latch(input: PadInput, value: Float) {
        val i = input.ordinal
        latched[i] = if (latched[i]) value >= RELEASE else value >= PRESS
    }

    private fun active(input: PadInput, s: PadState): Boolean = when (input) {
        PadInput.DPAD_UP -> s.dpadUp
        PadInput.DPAD_DOWN -> s.dpadDown
        PadInput.DPAD_LEFT -> s.dpadLeft
        PadInput.DPAD_RIGHT -> s.dpadRight

        PadInput.LSTICK_UP, PadInput.LSTICK_DOWN, PadInput.LSTICK_LEFT, PadInput.LSTICK_RIGHT,
        PadInput.RSTICK_UP, PadInput.RSTICK_DOWN, PadInput.RSTICK_LEFT, PadInput.RSTICK_RIGHT,
        -> latched[input.ordinal]

        PadInput.A -> s.isButton(PadButton.A)
        PadInput.B -> s.isButton(PadButton.B)
        PadInput.X -> s.isButton(PadButton.X)
        PadInput.Y -> s.isButton(PadButton.Y)
        PadInput.L1 -> s.isButton(PadButton.L1)
        PadInput.R1 -> s.isButton(PadButton.R1)
        PadInput.L2 -> s.isButton(PadButton.L2) || latched[input.ordinal]
        PadInput.R2 -> s.isButton(PadButton.R2) || latched[input.ordinal]

        PadInput.START -> s.isButton(PadButton.START)
        PadInput.SELECT -> s.isButton(PadButton.SELECT)
        PadInput.HOME -> s.isButton(PadButton.MODE)
        PadInput.L3 -> s.isButton(PadButton.THUMB_L)
        PadInput.R3 -> s.isButton(PadButton.THUMB_R)
    }

    companion object {
        const val PRESS = 0.5f
        const val RELEASE = 0.35f
    }
}
