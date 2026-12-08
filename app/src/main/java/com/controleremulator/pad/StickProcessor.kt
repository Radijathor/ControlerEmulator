package com.controleremulator.pad

import com.controleremulator.layout.StickOriginMode
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Turns a thumb position into an analog stick value. Pure maths, no Android types,
 * so it is unit-testable on the JVM.
 *
 * Coordinates are pixels in whatever space the caller uses (the view uses screen
 * space). Output follows the [com.controleremulator.hid.PadState] convention:
 * -1..1 with **y positive meaning down**.
 *
 * Pipeline per update:
 *  1. origin: FIXED = element centre; FLOATING/FOLLOWING = the touch-down point.
 *     FOLLOWING additionally drags the origin along behind the thumb once the
 *     thumb is further than [radius] from it, so the distance never exceeds
 *     [radius].
 *  2. `delta = touch - origin`, `mag = |delta| / radius`.
 *  3. Clamp to the unit circle by MAGNITUDE (the whole vector is scaled), never
 *     per axis. Per-axis clamping lets a full diagonal reach 1.41.
 *  4. Saturation: `m = min(mag / saturation, 1)`.
 *  5. Dead zone with hysteresis (see [hysteresis]) which rescales the remainder
 *     so output still spans 0..1 smoothly.
 *  6. Curve: `out = rescaled ^ curve`, applied to the magnitude only; direction
 *     is preserved.
 */
class StickProcessor(
    var mode: StickOriginMode = StickOriginMode.FLOATING,
    /** Throw radius in pixels. Must be > 0. */
    var radius: Float = 100f,
    /** Inner dead zone as a fraction of (saturated) travel. */
    var deadzone: Float = 0.12f,
    /** Fraction of [radius] at which full deflection is reached. */
    var saturation: Float = 0.90f,
    /** Response exponent. 1 = linear. */
    var curve: Float = 1.0f,
    /**
     * How far below [deadzone] the exit threshold sits, as a fraction of travel.
     * Entry happens at `deadzone`, exit at `deadzone - hysteresis`. Once engaged,
     * the rescale starts from the exit threshold, so the output never returns to
     * zero while the thumb jitters across the entry edge. The cost is a tiny step
     * on first entry of `hysteresis / (1 - exit)` (about 2% by default).
     */
    var hysteresis: Float = DEFAULT_HYSTERESIS,
) {
    /** True between [press] and [release]. */
    var active: Boolean = false
        private set

    /** Current origin in pixels. For FOLLOWING this moves. */
    var originX: Float = 0f
        private set
    var originY: Float = 0f
        private set

    /** Output, -1..1, y down. Magnitude never exceeds 1. */
    var outX: Float = 0f
        private set
    var outY: Float = 0f
        private set

    /**
     * Knob position in pixels, CLAMPED to [radius] from the origin. Draw the knob
     * here, never at the raw thumb position. Equals the origin when idle.
     */
    var knobX: Float = 0f
        private set
    var knobY: Float = 0f
        private set

    /** True once the thumb is outside the dead zone (with hysteresis applied). */
    var engaged: Boolean = false
        private set

    val magnitude: Float get() = hypot(outX, outY)

    /**
     * Thumb landed. [centreX]/[centreY] is the element centre, used as the origin
     * only by FIXED mode.
     */
    fun press(touchX: Float, touchY: Float, centreX: Float, centreY: Float) {
        active = true
        engaged = false
        if (mode == StickOriginMode.FIXED) {
            originX = centreX
            originY = centreY
        } else {
            originX = touchX
            originY = touchY
        }
        update(touchX, touchY)
    }

    fun move(touchX: Float, touchY: Float) {
        if (!active) return
        update(touchX, touchY)
    }

    /** Release snaps to centre immediately. */
    fun release() {
        active = false
        engaged = false
        outX = 0f
        outY = 0f
        knobX = originX
        knobY = originY
    }

    private fun update(touchX: Float, touchY: Float) {
        val r = max(radius, MIN_RADIUS)
        var dx = touchX - originX
        var dy = touchY - originY
        var dist = hypot(dx, dy)

        if (mode == StickOriginMode.FOLLOWING && dist > r) {
            // Drag the origin along so the thumb sits exactly on the rim.
            val excess = dist - r
            originX += dx / dist * excess
            originY += dy / dist * excess
            dx = touchX - originX
            dy = touchY - originY
            dist = hypot(dx, dy)
        }

        // Clamp to the unit circle by magnitude.
        val mag = dist / r
        val clampedMag = min(mag, 1f)
        val ux: Float
        val uy: Float
        if (dist > 0f) {
            ux = dx / dist
            uy = dy / dist
        } else {
            ux = 0f
            uy = 0f
        }
        knobX = originX + ux * clampedMag * r
        knobY = originY + uy * clampedMag * r

        // Saturation.
        val sat = saturation.coerceIn(MIN_SATURATION, 1f)
        val m = min(clampedMag / sat, 1f)

        // Dead zone with hysteresis.
        val dz = deadzone.coerceIn(0f, MAX_DEADZONE)
        val exit = max(0f, dz - min(max(hysteresis, 0f), dz))
        if (engaged) {
            if (m <= 0f || m < exit) engaged = false
        } else if (m > 0f && m >= dz) {
            engaged = true
        }

        if (!engaged) {
            outX = 0f
            outY = 0f
            return
        }

        val rescaled = ((m - exit) / (1f - exit)).coerceIn(0f, 1f)
        val shaped = if (curve == 1f) rescaled else rescaled.pow(curve.coerceAtLeast(MIN_CURVE))
        outX = ux * shaped
        outY = uy * shaped
    }

    companion object {
        const val DEFAULT_HYSTERESIS = 0.02f
        private const val MIN_RADIUS = 1f
        private const val MIN_SATURATION = 0.05f
        private const val MAX_DEADZONE = 0.95f
        private const val MIN_CURVE = 0.1f
    }
}
