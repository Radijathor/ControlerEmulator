package com.controleremulator.keymap

import com.controleremulator.hid.HidKeys
import org.json.JSONObject

/** Where a [PadInput] sits on the binding screen. */
enum class InputSection(val label: String) {
    DPAD("D-pad"),
    LEFT_STICK("Left stick"),
    BUTTONS("Buttons"),
    RIGHT_STICK("Right stick"),
    SYSTEM("Start, Select and stick clicks"),
}

/**
 * Every input keyboard mode can turn into a key.
 *
 * Declaration order matters twice: it is the order of rows on the binding
 * screen, and it is the priority when more than six non-modifier keys are held
 * at once (the report has six slots). Movement comes first so it is never the
 * thing that gets dropped.
 *
 * Stick directions are independent per axis, so a diagonal holds two keys,
 * which is how keyboard games expect diagonals.
 *
 * Persisted by [name], never by ordinal, so reordering this enum is safe.
 */
enum class PadInput(val label: String, val section: InputSection) {
    DPAD_UP("Up", InputSection.DPAD),
    DPAD_DOWN("Down", InputSection.DPAD),
    DPAD_LEFT("Left", InputSection.DPAD),
    DPAD_RIGHT("Right", InputSection.DPAD),

    LSTICK_UP("Up", InputSection.LEFT_STICK),
    LSTICK_DOWN("Down", InputSection.LEFT_STICK),
    LSTICK_LEFT("Left", InputSection.LEFT_STICK),
    LSTICK_RIGHT("Right", InputSection.LEFT_STICK),

    A("A", InputSection.BUTTONS),
    B("B", InputSection.BUTTONS),
    X("X", InputSection.BUTTONS),
    Y("Y", InputSection.BUTTONS),
    L1("L1", InputSection.BUTTONS),
    R1("R1", InputSection.BUTTONS),
    L2("L2", InputSection.BUTTONS),
    R2("R2", InputSection.BUTTONS),

    RSTICK_UP("Up", InputSection.RIGHT_STICK),
    RSTICK_DOWN("Down", InputSection.RIGHT_STICK),
    RSTICK_LEFT("Left", InputSection.RIGHT_STICK),
    RSTICK_RIGHT("Right", InputSection.RIGHT_STICK),

    START("Start", InputSection.SYSTEM),
    SELECT("Select", InputSection.SYSTEM),
    HOME("Home", InputSection.SYSTEM),
    L3("Left stick click", InputSection.SYSTEM),
    R3("Right stick click", InputSection.SYSTEM),
}

/**
 * Which key each [PadInput] sends in keyboard mode. Immutable: edits return a
 * new map, so the transport's sender thread can hold one without locking.
 *
 * A value of [HidKeys.NONE] means the input sends nothing.
 */
class KeyMap private constructor(private val usages: IntArray) {

    fun usageFor(input: PadInput): Int = usages[input.ordinal]

    /** A copy with one binding changed. An unknown usage is refused rather than stored. */
    fun with(input: PadInput, usage: Int): KeyMap {
        require(HidKeys.isKnown(usage)) { "unknown key usage 0x%02X".format(usage) }
        val copy = usages.copyOf()
        copy[input.ordinal] = usage
        return KeyMap(copy)
    }

    /**
     * Stored by input name, with every input written out (unbound as 0), so a
     * later version can tell "deliberately unbound" from "did not exist yet".
     */
    fun toJson(): String {
        val bindings = JSONObject()
        for (input in PadInput.entries) bindings.put(input.name, usages[input.ordinal])
        return JSONObject()
            .put("schema", SCHEMA)
            .put("bindings", bindings)
            .toString()
    }

    override fun equals(other: Any?): Boolean = other is KeyMap && usages.contentEquals(other.usages)

    override fun hashCode(): Int = usages.contentHashCode()

    override fun toString(): String =
        PadInput.entries.joinToString(prefix = "KeyMap(", postfix = ")") { "${it.name}=${HidKeys.label(usageFor(it))}" }

    companion object {

        const val SCHEMA: Int = 1

        /**
         * The common PC conventions: WASD on the left stick, arrows on the
         * d-pad, Space to confirm or jump, Esc to back out, Enter on Start, Tab
         * on Select, Shift and Ctrl on the triggers. The right stick and Home
         * start unbound: there is no convention for them worth guessing at.
         */
        val DEFAULT: KeyMap = KeyMap(IntArray(PadInput.entries.size)).let { empty ->
            var m = empty
            fun bind(input: PadInput, usage: Int) { m = m.with(input, usage) }

            bind(PadInput.DPAD_UP, HidKeys.UP)
            bind(PadInput.DPAD_DOWN, HidKeys.DOWN)
            bind(PadInput.DPAD_LEFT, HidKeys.LEFT)
            bind(PadInput.DPAD_RIGHT, HidKeys.RIGHT)

            bind(PadInput.LSTICK_UP, HidKeys.letter('W'))
            bind(PadInput.LSTICK_DOWN, HidKeys.letter('S'))
            bind(PadInput.LSTICK_LEFT, HidKeys.letter('A'))
            bind(PadInput.LSTICK_RIGHT, HidKeys.letter('D'))

            bind(PadInput.A, HidKeys.SPACE)
            bind(PadInput.B, HidKeys.ESCAPE)
            bind(PadInput.X, HidKeys.letter('E'))
            bind(PadInput.Y, HidKeys.letter('R'))
            bind(PadInput.L1, HidKeys.letter('Q'))
            bind(PadInput.R1, HidKeys.letter('F'))
            bind(PadInput.L2, HidKeys.LEFT_CTRL)
            bind(PadInput.R2, HidKeys.LEFT_SHIFT)

            bind(PadInput.START, HidKeys.ENTER)
            bind(PadInput.SELECT, HidKeys.TAB)
            bind(PadInput.L3, HidKeys.letter('C'))
            bind(PadInput.R3, HidKeys.letter('V'))
            m
        }

        /**
         * Never throws. Null, garbage or a newer schema yields [DEFAULT]; an
         * input missing from the JSON keeps its default (it did not exist when
         * the map was saved); an unknown input name is ignored; a usage this
         * build cannot send falls back to that input's default.
         */
        fun fromJson(json: String?): KeyMap {
            if (json.isNullOrBlank()) return DEFAULT
            return try {
                val root = JSONObject(json)
                if (root.optInt("schema", -1) > SCHEMA) return DEFAULT
                val bindings = root.optJSONObject("bindings") ?: return DEFAULT
                var m = DEFAULT
                for (input in PadInput.entries) {
                    if (!bindings.has(input.name)) continue
                    val usage = bindings.optInt(input.name, -1)
                    if (HidKeys.isKnown(usage)) m = m.with(input, usage)
                }
                m
            } catch (e: Exception) {
                // org.json throws JSONException; anything else here is equally a bad file.
                DEFAULT
            }
        }
    }
}
