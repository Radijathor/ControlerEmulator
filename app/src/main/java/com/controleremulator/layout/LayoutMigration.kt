package com.controleremulator.layout

import kotlin.math.min

/**
 * Upgrades schema-1 layouts, where the face buttons were one BUTTON_CLUSTER and
 * the d-pad one DPAD_AREA, to schema 2, where every control is its own element.
 *
 * The split keeps the layout where it was: each new element is placed where the
 * old runtime drew it, so a user's arrangement does not move on upgrade. The
 * factors below therefore mirror the artwork proportions the old drawing code
 * used and must not be tuned independently of that history.
 *
 * Pure: no Android types, the input is never mutated.
 */
object LayoutMigration {

    /** Face button centre distance and radius, as fractions of the cluster's base radius. */
    private const val CLUSTER_OFFSET = 0.64f
    private const val CLUSTER_RADIUS = 0.36f

    /**
     * D-pad arm geometry as fractions of the d-pad's base radius. The old cross
     * had arms 0.34 wide reaching out to 1.0; four squares of half-size 0.33
     * centred 0.67 out cover the same span and leave the old centre square empty.
     */
    private const val ARM_DISTANCE = 0.67f
    private const val ARM_HALF = 0.33f

    /** Touch area multiplier for a face button; neighbours are close, so keep it modest. */
    const val FACE_REACH = 1.3f

    /**
     * Touch area multiplier for a d-pad arm. The concave corners of the cross sit
     * 0.34 of the base from the centre on both axes, while an arm's half-size is
     * 0.33, so reach must exceed ~1.03 for both neighbours to cover that corner.
     * 1.4 makes a diagonal a comfortable band around the corner, yet a touch at
     * the end of an arm is still clear of its neighbours.
     */
    const val DPAD_ARM_REACH = 1.4f

    private val CLUSTER_ORDER = listOf(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST)

    fun splitLegacy(layout: PadLayout): PadLayout {
        val out = layout.deepCopy()
        val aspect = if (layout.designedAspect.isFinite() && layout.designedAspect > 0f) layout.designedAspect else 2f
        val result = mutableListOf<PadElement>()
        for (e in out.elements) {
            when (e.type) {
                ElementType.BUTTON_CLUSTER -> splitCluster(e, aspect, result)
                ElementType.DPAD_AREA -> splitDpad(e, aspect, result)
                else -> result.add(e)
            }
        }
        out.elements.clear()
        out.elements.addAll(result)
        out.schema = PadLayout.SCHEMA_VERSION
        return out
    }

    private fun splitCluster(e: PadElement, aspect: Float, into: MutableList<PadElement>) {
        // Height units keep circles round: x is divided by the aspect to get back to normalised.
        val base = min(e.rx * aspect, e.ry)
        val off = base * CLUSTER_OFFSET
        val r = base * CLUSTER_RADIUS
        for (dir in CLUSTER_ORDER) {
            val bit = e.directionBindings[dir] ?: continue
            val (ux, uy) = unit(dir)
            into.add(
                PadElement(
                    id = "${e.id}_$dir",
                    type = ElementType.BUTTON,
                    cx = e.cx + ux * off / aspect,
                    cy = e.cy + uy * off,
                    rx = r / aspect,
                    ry = r,
                    shape = HitShape.RADIAL,
                    reach = FACE_REACH,
                    visible = e.visible,
                    opacity = e.opacity,
                    binding = bit,
                    group = PadLayout.GROUP_FACE,
                ),
            )
        }
    }

    private fun splitDpad(e: PadElement, aspect: Float, into: MutableList<PadElement>) {
        val base = min(e.rx * aspect, e.ry)
        val d = base * ARM_DISTANCE
        val h = base * ARM_HALF
        for (dir in CLUSTER_ORDER) {
            val (ux, uy) = unit(dir)
            into.add(
                PadElement(
                    id = "${e.id}_$dir",
                    type = ElementType.DPAD_BUTTON,
                    cx = e.cx + ux * d / aspect,
                    cy = e.cy + uy * d,
                    rx = h / aspect,
                    ry = h,
                    shape = HitShape.RECT,
                    reach = DPAD_ARM_REACH,
                    visible = e.visible,
                    opacity = e.opacity,
                    diagonals = e.diagonals,
                    direction = dir,
                    group = PadLayout.GROUP_DPAD,
                ),
            )
        }
    }

    /** Screen-space unit step (y down) for a compass direction. */
    private fun unit(dir: String): Pair<Float, Float> = when (dir) {
        Direction.NORTH -> 0f to -1f
        Direction.SOUTH -> 0f to 1f
        Direction.EAST -> 1f to 0f
        else -> -1f to 0f
    }
}
