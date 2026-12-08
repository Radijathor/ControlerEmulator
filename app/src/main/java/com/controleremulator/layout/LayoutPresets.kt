package com.controleremulator.layout

import com.controleremulator.hid.PadButton

/**
 * The two shipped layouts, built in code so they can always be restored.
 *
 * Authoring units: coordinates are written in "height units" (H = 1, W = 2 at the
 * designed aspect of 2.0) because the short edge is what thumbs and fingertips
 * relate to. [xh] is a horizontal position in height units (0..2), [y] a vertical
 * position (0..1) and sizes are half-extents in height units. The helpers convert
 * to the model's normalised coordinates and keep circles round.
 *
 * Ergonomics, per the spec:
 *  - Primary controls sit in the arcs the thumbs sweep from the bottom corners.
 *  - The middle band (about xh 0.85..1.15) is empty at thumb height; the only
 *    things near the horizontal centre are the Start/Select/Home pills on the top
 *    edge, away from both thumb arcs.
 *  - Shoulders are along the top edge, under the index fingers.
 *  - Live hit areas (drawn size times reach) stay clear of the outermost ~4% of
 *    the width, and the view additionally refuses to claim touches inside the
 *    system gesture insets.
 */
object LayoutPresets {
    const val MODERN_ID = "preset-modern"
    const val RETRO_ID = "preset-retro"
    const val DESIGNED_ASPECT = 2.0f

    fun all(): List<PadLayout> = listOf(modern(), retro())

    fun byId(id: String): PadLayout? = when (id) {
        MODERN_ID -> modern()
        RETRO_ID -> retro()
        else -> null
    }

    fun isPreset(id: String): Boolean = id == MODERN_ID || id == RETRO_ID

    // The presets are authored as one cluster and one d-pad, then split, so they are guaranteed to
    // agree with migrated schema-1 user layouts.
    fun modern(): PadLayout = LayoutMigration.splitLegacy(modernLegacy())

    fun retro(): PadLayout = LayoutMigration.splitLegacy(retroLegacy())

    private fun modernLegacy(): PadLayout = PadLayout(
        id = MODERN_ID,
        name = "Modern",
        designedAspect = DESIGNED_ASPECT,
        elements = mutableListOf(
            // Left thumb: stick high, d-pad low and slightly inward.
            stick("left_stick", StickSide.LEFT, xh = 0.36f, y = 0.50f, r = 0.165f, click = PadButton.THUMB_L),
            dpad("dpad", xh = 0.70f, y = 0.80f, r = 0.12f),
            // Right thumb: face diamond at the corner, stick inward and low.
            face("face", xh = 1.64f, y = 0.52f, r = 0.19f),
            stick("right_stick", StickSide.RIGHT, xh = 1.34f, y = 0.78f, r = 0.14f, click = PadButton.THUMB_R),
            // Shoulders along the top.
            shoulder("l2", PadButton.L2, "L2", xh = 0.24f, y = 0.10f, hw = 0.13f),
            shoulder("l1", PadButton.L1, "L1", xh = 0.50f, y = 0.10f, hw = 0.13f),
            shoulder("r1", PadButton.R1, "R1", xh = 1.50f, y = 0.10f, hw = 0.13f),
            shoulder("r2", PadButton.R2, "R2", xh = 1.76f, y = 0.10f, hw = 0.13f),
            // Secondary controls, top centre, away from the thumb arcs.
            pill("select", PadButton.SELECT, "Select", xh = 0.78f, y = 0.10f),
            pill("home", PadButton.MODE, "Home", xh = 1.00f, y = 0.10f),
            pill("start", PadButton.START, "Start", xh = 1.22f, y = 0.10f),
        ),
    )

    private fun retroLegacy(): PadLayout = PadLayout(
        id = RETRO_ID,
        name = "Retro",
        designedAspect = DESIGNED_ASPECT,
        elements = mutableListOf(
            dpad("dpad", xh = 0.46f, y = 0.58f, r = 0.27f),
            face("face", xh = 1.54f, y = 0.58f, r = 0.29f),
            shoulder("l1", PadButton.L1, "L1", xh = 0.42f, y = 0.10f, hw = 0.17f),
            shoulder("r1", PadButton.R1, "R1", xh = 1.58f, y = 0.10f, hw = 0.17f),
            pill("select", PadButton.SELECT, "Select", xh = 0.82f, y = 0.10f),
            pill("start", PadButton.START, "Start", xh = 1.18f, y = 0.10f),
        ),
    )

    // ---- helpers ---------------------------------------------------------

    private fun nx(xh: Float) = xh / DESIGNED_ASPECT

    private fun stick(id: String, side: StickSide, xh: Float, y: Float, r: Float, click: Int) = PadElement(
        id = id,
        type = ElementType.STICK,
        cx = nx(xh), cy = y,
        rx = nx(r), ry = r,
        shape = HitShape.RADIAL,
        reach = 1.5f,
        side = side,
        originMode = StickOriginMode.FLOATING,
        clickBinding = click,
    )

    private fun dpad(id: String, xh: Float, y: Float, r: Float) = PadElement(
        id = id,
        type = ElementType.DPAD_AREA,
        cx = nx(xh), cy = y,
        rx = nx(r), ry = r,
        shape = HitShape.RADIAL,
        reach = 1.15f,
        diagonals = true,
    )

    /** A, B, X, Y diamond: A bottom, B right, X left, Y top. */
    private fun face(id: String, xh: Float, y: Float, r: Float) = PadElement(
        id = id,
        type = ElementType.BUTTON_CLUSTER,
        cx = nx(xh), cy = y,
        rx = nx(r), ry = r,
        shape = HitShape.RADIAL,
        reach = 1.15f,
        diagonals = true,
        directionBindings = mutableMapOf(
            Direction.SOUTH to PadButton.A,
            Direction.EAST to PadButton.B,
            Direction.WEST to PadButton.X,
            Direction.NORTH to PadButton.Y,
        ),
    )

    private fun shoulder(id: String, bit: Int, label: String, xh: Float, y: Float, hw: Float) = PadElement(
        id = id,
        type = ElementType.BUTTON,
        cx = nx(xh), cy = y,
        rx = nx(hw), ry = 0.07f,
        shape = HitShape.RECT,
        reach = 1.15f,
        binding = bit,
        label = label,
    )

    private fun pill(id: String, bit: Int, label: String, xh: Float, y: Float) = PadElement(
        id = id,
        type = ElementType.BUTTON,
        cx = nx(xh), cy = y,
        rx = nx(0.09f), ry = 0.045f,
        shape = HitShape.RECT,
        reach = 1.2f,
        binding = bit,
        label = label,
    )
}
