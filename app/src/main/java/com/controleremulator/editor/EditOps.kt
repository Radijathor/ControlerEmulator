package com.controleremulator.editor

import com.controleremulator.layout.PadElement
import com.controleremulator.layout.Zone

/**
 * The arithmetic behind the editor's panel and gestures, kept free of views so
 * it can be tested. Every function that can refuse leaves its inputs untouched
 * when it does, so callers never have to undo a half-applied change.
 */
object EditOps {
    const val MIN_PERCENT = 0.40f
    const val MAX_PERCENT = 2.50f
    const val STEP = 1.1f

    const val MIN_RY = 0.03f
    const val MAX_RY = 0.40f

    const val MIN_ZONE = 0.1f

    enum class Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    /** An element's size as a fraction of [reference]'s. Height decides, since width follows the ratio. */
    fun percentOf(el: PadElement, reference: PadElement): Float =
        if (reference.ry <= 0f) 1f else el.ry / reference.ry

    /**
     * Sets [el] to [percent] of the reference size, keeping its own rx:ry ratio. [percent] is
     * clamped to [MIN_PERCENT]..[MAX_PERCENT] and the result to the ry limits.
     */
    fun setSizePercent(el: PadElement, referenceRy: Float, percent: Float) {
        if (referenceRy <= 0f || el.ry <= 0f) return
        val ry = (referenceRy * percent.coerceIn(MIN_PERCENT, MAX_PERCENT)).coerceIn(MIN_RY, MAX_RY)
        el.rx = el.rx * (ry / el.ry)
        el.ry = ry
    }

    /** Multiplies [el]'s size by [factor], keeping ratio and respecting the ry limits. */
    fun stepScale(el: PadElement, factor: Float) = scaleFrom(el, el, factor)

    /**
     * Writes [source] scaled by [factor] into [target] (the same element, or a live copy of a
     * gesture's start state). The ry limits are applied by shrinking the factor, not by
     * distorting the shape.
     */
    fun scaleFrom(source: PadElement, target: PadElement, factor: Float) {
        if (source.ry <= 0f) return
        val ry = (source.ry * factor).coerceIn(MIN_RY, MAX_RY)
        val f = ry / source.ry
        target.rx = source.rx * f
        target.ry = ry
    }

    /** Group scaling about the mean of the members' centres. See [scaleGroupFrom]. */
    fun stepScaleGroup(members: List<PadElement>, factor: Float): Boolean =
        scaleGroupFrom(members, members, factor)

    /**
     * Scales every member's size and its offset from the group centre by [factor], so the group
     * grows as one shape. [starts] and [targets] pair up by index; [starts] is read in full
     * before anything is written, so they may be the same list. Returns false and writes
     * nothing if any member would leave 0..1 or its ry limits: a clamp would distort the group.
     */
    fun scaleGroupFrom(starts: List<PadElement>, targets: List<PadElement>, factor: Float): Boolean {
        if (starts.isEmpty() || starts.size != targets.size || factor <= 0f) return false
        val mx = starts.sumOf { it.cx.toDouble() }.toFloat() / starts.size
        val my = starts.sumOf { it.cy.toDouble() }.toFloat() / starts.size
        val out = FloatArray(starts.size * 4)
        for ((i, s) in starts.withIndex()) {
            val cx = mx + (s.cx - mx) * factor
            val cy = my + (s.cy - my) * factor
            val rx = s.rx * factor
            val ry = s.ry * factor
            if (cx < 0f || cx > 1f || cy < 0f || cy > 1f) return false
            if (ry < MIN_RY - EPS || ry > MAX_RY + EPS) return false
            out[i * 4] = cx; out[i * 4 + 1] = cy; out[i * 4 + 2] = rx; out[i * 4 + 3] = ry
        }
        for ((i, t) in targets.withIndex()) {
            t.cx = out[i * 4]; t.cy = out[i * 4 + 1]; t.rx = out[i * 4 + 2]; t.ry = out[i * 4 + 3]
        }
        return true
    }

    /**
     * How far a group may shift along one axis: [delta] limited so the member with the smallest
     * and the one with the largest coordinate both stay within 0..1. Moving the group by one
     * common delta keeps its shape, where clamping each member separately would not.
     */
    fun clampShift(coords: List<Float>, delta: Float): Float {
        if (coords.isEmpty()) return delta
        return delta.coerceIn(-(coords.min()), 1f - coords.max())
    }

    /**
     * [zone] with [corner] dragged to ([x], [y]), both normalised. The corner stays within 0..1
     * and at least [minSize] from the opposite edges, so a zone cannot invert or collapse.
     */
    fun resizeZone(zone: Zone, corner: Corner, x: Float, y: Float, minSize: Float = MIN_ZONE): Zone {
        val movesLeft = corner == Corner.TOP_LEFT || corner == Corner.BOTTOM_LEFT
        val movesTop = corner == Corner.TOP_LEFT || corner == Corner.TOP_RIGHT
        var l = zone.left
        var t = zone.top
        var r = zone.right
        var b = zone.bottom
        if (movesLeft) l = x.coerceIn(0f, (r - minSize).coerceAtLeast(0f)) else r = x.coerceIn((l + minSize).coerceAtMost(1f), 1f)
        if (movesTop) t = y.coerceIn(0f, (b - minSize).coerceAtLeast(0f)) else b = y.coerceIn((t + minSize).coerceAtMost(1f), 1f)
        return Zone(l, t, r, b)
    }

    /**
     * [zone] shifted by ([dx], [dy]) with its size unchanged. The shift is limited so the whole
     * zone stays within 0..1: clamping each edge separately would squash it against the border.
     */
    fun moveZone(zone: Zone, dx: Float, dy: Float): Zone {
        val w = zone.right - zone.left
        val h = zone.bottom - zone.top
        val l = (zone.left + dx).coerceIn(0f, (1f - w).coerceAtLeast(0f))
        val t = (zone.top + dy).coerceIn(0f, (1f - h).coerceAtLeast(0f))
        return Zone(l, t, l + w, t + h)
    }

    // Float noise from repeated steps must not refuse a step that lands exactly on a limit.
    private const val EPS = 1e-5f
}
