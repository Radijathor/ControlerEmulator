package com.controleremulator.layout

import kotlin.math.abs

/**
 * Rescales a layout when the viewport aspect differs from the one it was designed
 * for, using RetroArch's "snapped" rule: an element whose centre is in the outer
 * bands (x below [LOW_BAND] or above [HIGH_BAND]) pins toward that edge, while a
 * central one keeps its relative position.
 *
 * Assumptions: the app is landscape-only and the height is the short, constant
 * axis, so only X is remapped, and physical size is held by rescaling the
 * normalised half-extents.
 *
 *  - Wider viewport (`viewport > designed`): `ratio = designed / viewport < 1`.
 *    Left band: `cx' = cx * ratio` (same physical distance from the left edge).
 *    Right band: `cx' = 1 - (1 - cx) * ratio`. Centre: unchanged. `rx' = rx * ratio`
 *    everywhere, so circles stay round and keep their physical size.
 *  - Narrower viewport: there is less room, so positions are kept (every element
 *    stays "relative") and the artwork is shrunk to stay round:
 *    `ry' = ry * viewport / designed`. Nothing can overflow because relative
 *    positions already fit.
 *
 * Elements that share a group move as a unit; see [fitGroupsWide]. Zones are not fitted.
 *
 * Pure function: the input is never mutated, a deep copy is returned with
 * `designedAspect` set to the viewport aspect.
 */
object AspectFitter {
    const val LOW_BAND = 0.45f
    const val HIGH_BAND = 0.55f

    /** Aspects closer than this are treated as equal. */
    const val EPSILON = 0.005f

    fun fit(layout: PadLayout, viewportAspect: Float): PadLayout {
        val out = layout.deepCopy()
        val designed = layout.designedAspect
        if (!viewportAspect.isFinite() || viewportAspect <= 0f) return out
        if (!designed.isFinite() || designed <= 0f) {
            out.designedAspect = viewportAspect
            return out
        }
        if (abs(viewportAspect - designed) < EPSILON) return out

        val ratio = designed / viewportAspect
        out.designedAspect = viewportAspect
        if (ratio < 1f) {
            fitGroupsWide(out, ratio)
            for (e in out.elements) {
                if (e.group == null) e.cx = remapX(e.cx, ratio)
                e.rx *= ratio
            }
        } else {
            for (e in out.elements) e.ry /= ratio
        }
        return out
    }

    /**
     * A group is remapped by its centre, so a d-pad straddling a band boundary is not
     * pulled apart by its members landing in different bands. Offsets from the centre
     * shrink by [ratio] like the half-extents do: the group keeps its physical spacing,
     * so arms neither overlap nor open gaps.
     */
    private fun fitGroupsWide(layout: PadLayout, ratio: Float) {
        val done = HashSet<String>()
        for (e in layout.elements) {
            val g = e.group ?: continue
            if (!done.add(g)) continue
            val members = layout.groupMembers(g)
            val mean = members.sumOf { it.cx.toDouble() }.toFloat() / members.size
            val centre = remapX(mean, ratio)
            for (m in members) m.cx = centre + (m.cx - mean) * ratio
        }
    }

    /** Snapped rule for the wide case. Exposed for tests. */
    fun remapX(cx: Float, ratio: Float): Float = when {
        cx < LOW_BAND -> cx * ratio
        cx > HIGH_BAND -> 1f - (1f - cx) * ratio
        else -> cx
    }
}
