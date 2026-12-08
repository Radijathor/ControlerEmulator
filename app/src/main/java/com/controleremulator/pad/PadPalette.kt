package com.controleremulator.pad

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The colours every control is drawn with, derived from the layout's one button colour.
 * With a null button colour it equals the built-in look exactly. Pure Kotlin so it can be unit tested.
 */
class PadPalette private constructor(
    val fill: Int,
    val knob: Int,
    val stroke: Int,
    val label: Int,
    val labelPressed: Int,
    val accent: Int,
    val accentLight: Int,
) {
    override fun equals(other: Any?): Boolean = other is PadPalette &&
        fill == other.fill && knob == other.knob && stroke == other.stroke && label == other.label &&
        labelPressed == other.labelPressed && accent == other.accent && accentLight == other.accentLight

    override fun hashCode(): Int = listOf(fill, knob, stroke, label, labelPressed, accent, accentLight).hashCode()

    companion object {
        const val DEFAULT_FILL = 0xFF1B1E26.toInt()
        const val DEFAULT_KNOB = 0xFF39404E.toInt()
        const val DEFAULT_STROKE = 0xFFF2F4F8.toInt()
        const val DEFAULT_LABEL = 0xFFF2F4F8.toInt()
        const val LABEL_PRESSED = 0xFF08111A.toInt()
        const val DEFAULT_ACCENT = 0xFF4FC3F7.toInt()
        const val DEFAULT_ACCENT_LIGHT = 0xFFB3E5FC.toInt()

        private const val NEAR_WHITE = 0xFFF2F4F8.toInt()
        private const val NEAR_BLACK = 0xFF101318.toInt()

        val DEFAULT = PadPalette(
            DEFAULT_FILL, DEFAULT_KNOB, DEFAULT_STROKE, DEFAULT_LABEL, LABEL_PRESSED,
            DEFAULT_ACCENT, DEFAULT_ACCENT_LIGHT,
        )

        fun from(buttonColor: Int?): PadPalette {
            if (buttonColor == null) return DEFAULT
            val fill = buttonColor or (0xFF shl 24)
            val light = luminance(fill) > 0.5f
            val ink = if (light) NEAR_BLACK else NEAR_WHITE
            return PadPalette(
                fill = fill,
                knob = if (light) blend(fill, 0xFF000000.toInt(), 0.15f) else blend(fill, 0xFFFFFFFF.toInt(), 0.15f),
                stroke = ink,
                label = ink,
                labelPressed = LABEL_PRESSED,
                accent = blend(fill, 0xFFFFFFFF.toInt(), 0.55f),
                accentLight = blend(fill, 0xFFFFFFFF.toInt(), 0.80f),
            )
        }

        /** WCAG relative luminance, 0 (black) to 1 (white). */
        fun luminance(color: Int): Float {
            fun lin(c: Int): Double {
                val s = c / 255.0
                return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            }
            val r = lin((color shr 16) and 0xFF)
            val g = lin((color shr 8) and 0xFF)
            val b = lin(color and 0xFF)
            return (0.2126 * r + 0.7152 * g + 0.0722 * b).toFloat()
        }

        /** [from] moved [t] (0..1) of the way toward [to], per channel, opaque. */
        fun blend(from: Int, to: Int, t: Float): Int {
            fun ch(shift: Int): Int {
                val a = (from shr shift) and 0xFF
                val b = (to shr shift) and 0xFF
                return (a + (b - a) * t).roundToInt().coerceIn(0, 255)
            }
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }
}
