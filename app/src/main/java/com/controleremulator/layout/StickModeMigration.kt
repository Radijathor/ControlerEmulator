package com.controleremulator.layout

/**
 * Stamps the stick-origin modes the user had chosen in Settings onto [layout]'s sticks, by side.
 * Used once, when the mode moved from a global setting into each layout; after that the layout
 * is the only place the mode lives. Idempotent, and leaves every non-stick element alone.
 */
fun applyLegacyStickModes(layout: PadLayout, left: StickOriginMode, right: StickOriginMode) {
    for (e in layout.elements) {
        if (e.type != ElementType.STICK) continue
        e.originMode = when (e.side) {
            StickSide.LEFT -> left
            StickSide.RIGHT -> right
        }
    }
}
