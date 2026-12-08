package com.controleremulator.layout

/**
 * The on-screen control layout model.
 *
 * The semantics here are borrowed from RetroArch's overlay format, which has had
 * years of real use across a huge spread of devices and games. Three things are
 * taken from it deliberately:
 *
 *  1. Normalised 0..1 coordinates, so a layout survives moving between screens.
 *  2. Centre plus half-extent, rather than a rectangle, which makes mirroring
 *     and scaling about a centre trivial.
 *  3. A hit area kept separate from the drawn artwork, because touch targets
 *     should be larger than what you see, especially for sticks.
 *
 * Its storage format is not borrowed. That format is a flat key/value text file
 * that silently drops comments and rewrites image paths on save, which is the
 * kind of data loss worth avoiding.
 */

enum class ElementType {
    /** A single button. */
    BUTTON,

    /**
     * One arm of a d-pad: presses one [Direction]. Arms that share a [PadElement.group]
     * behave as one d-pad at runtime: a thumb between two adjacent arms presses
     * both (a diagonal), and sliding moves the press from arm to arm.
     */
    DPAD_BUTTON,

    /**
     * LEGACY, schema 1 only: four buttons in a diamond resolved by angle.
     * Migrated to four [BUTTON]s on load; never created by this version.
     */
    BUTTON_CLUSTER,

    /**
     * LEGACY, schema 1 only: a d-pad resolved by angle from its centre.
     * Migrated to four [DPAD_BUTTON]s on load; never created by this version.
     */
    DPAD_AREA,

    /** An analog stick. */
    STICK,
}

/**
 * Where a FLOATING or FOLLOWING stick may be summoned: a touch anywhere in
 * this rectangle that is not on a button starts the stick under the thumb.
 *
 * Normalised 0..1 against the pad's safe area, and deliberately *not* run
 * through the aspect fitter: "the left half of the screen" should stay the
 * left half on any screen, whereas element positions need fitting.
 */
data class Zone(
    var left: Float,
    var top: Float,
    var right: Float,
    var bottom: Float,
) {
    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    companion object {
        /** The convention mobile games use: each stick owns its half of the screen. */
        fun defaultFor(side: StickSide): Zone = when (side) {
            StickSide.LEFT -> Zone(0f, 0f, 0.5f, 1f)
            StickSide.RIGHT -> Zone(0.5f, 0f, 1f, 1f)
        }
    }
}

/** How a stick decides where its centre is when a thumb lands. */
enum class StickOriginMode {
    /** Origin is the element centre. Predictable; punishes an off-centre thumb. */
    FIXED,

    /**
     * Origin is wherever the thumb touched down inside the activation zone.
     * The default, and what Apple's guidelines recommend for movement.
     */
    FLOATING,

    /**
     * Starts like FLOATING, then drags the origin along once the thumb passes
     * the radius, so the stick holds full deflection instead of capping out.
     */
    FOLLOWING,
}

enum class HitShape { RECT, RADIAL }

enum class StickSide { LEFT, RIGHT }

/** Compass keys used for cluster and d-pad direction bindings. */
object Direction {
    const val NORTH = "north"
    const val SOUTH = "south"
    const val EAST = "east"
    const val WEST = "west"
}

/**
 * One control on the pad surface.
 *
 * Coordinates are normalised 0..1 against the landscape viewport. [cx]/[cy] are
 * the centre and [rx]/[ry] the half-extent, so the drawn bounds are
 * `cx - rx .. cx + rx`. For a RADIAL shape the half-extents are the radii.
 *
 * Mutable because the editor drags and scales these directly.
 */
data class PadElement(
    val id: String,
    val type: ElementType,
    var cx: Float,
    var cy: Float,
    var rx: Float,
    var ry: Float,
    var shape: HitShape = HitShape.RADIAL,

    /**
     * Hit area as a multiple of the drawn size. Above 1 means the touch target
     * is bigger than the artwork, which is almost always what you want.
     */
    var reach: Float = 1.3f,

    var visible: Boolean = true,
    var opacity: Float = 0.55f,

    /** For BUTTON: which [com.controleremulator.hid.PadButton] bit it sends. */
    var binding: Int = -1,

    /** For BUTTON_CLUSTER and DPAD_AREA: [Direction] key to button bit. */
    var directionBindings: MutableMap<String, Int> = mutableMapOf(),

    /** Optional drawn label. Null means derive it from the binding. */
    var label: String? = null,

    /** For DPAD_AREA and BUTTON_CLUSTER: whether two directions can fire at once. */
    var diagonals: Boolean = true,

    /** For STICK: which stick this drives. */
    var side: StickSide = StickSide.LEFT,

    /** For STICK. */
    var originMode: StickOriginMode = StickOriginMode.FLOATING,

    /** Inner dead zone as a fraction of travel. */
    var deadzone: Float = 0.12f,

    /** Fraction of the radius at which full deflection is reached. */
    var saturation: Float = 0.90f,

    /** Response curve exponent. 1 is linear; 2 gives finer control near centre. */
    var curve: Float = 1.0f,

    /** For STICK: button bit sent on a tap without movement, or -1 for none. */
    var clickBinding: Int = -1,

    /** For DPAD_BUTTON: which [Direction] this arm presses. */
    var direction: String? = null,

    /**
     * Elements with the same group id are one unit for the editor's "whole
     * group" mode (move and scale together), and for DPAD_BUTTONs one d-pad at
     * runtime. Null for elements that stand alone.
     */
    var group: String? = null,

    /** For STICK: where it can be summoned. Null means [Zone.defaultFor] its side. */
    var zone: Zone? = null,
) {
    /** The zone a stick actually uses. */
    fun effectiveZone(): Zone = zone ?: Zone.defaultFor(side)

    val left get() = cx - rx
    val right get() = cx + rx
    val top get() = cy - ry
    val bottom get() = cy + ry
}

/**
 * A complete named arrangement.
 *
 * [designedAspect] is width/height of the viewport the layout was arranged on.
 * Without it, a layout built on a tall 21:9 phone drifts to useless positions on
 * a 16:9 tablet. See `AspectFitter` for how it is applied.
 */
data class PadLayout(
    val id: String,
    var name: String,
    var designedAspect: Float,
    val elements: MutableList<PadElement> = mutableListOf(),
    var schema: Int = SCHEMA_VERSION,
    /** Opaque 0xFFRRGGBB background painted under everything. Null draws nothing. */
    var backgroundColor: Int? = null,
    /** Opaque 0xFFRRGGBB fill for every control. Null keeps the built-in look. */
    var buttonColor: Int? = null,
) {
    fun findById(elementId: String): PadElement? = elements.firstOrNull { it.id == elementId }

    fun deepCopy(newId: String = id, newName: String = name): PadLayout = PadLayout(
        id = newId,
        name = newName,
        designedAspect = designedAspect,
        elements = elements.map {
            // Zone is a mutable class, so a shallow copy would share it with the original.
            it.copy(directionBindings = it.directionBindings.toMutableMap(), zone = it.zone?.copy())
        }.toMutableList(),
        schema = schema,
        backgroundColor = backgroundColor,
        buttonColor = buttonColor,
    )

    /** All elements in [groupId], in list order. */
    fun groupMembers(groupId: String): List<PadElement> = elements.filter { it.group == groupId }

    companion object {
        /**
         * 2: every control is its own element (d-pad arms and face buttons
         * split out of DPAD_AREA / BUTTON_CLUSTER), groups, stick zones.
         * Schema 1 files are migrated on load.
         */
        const val SCHEMA_VERSION = 2

        /** Group ids the presets and the schema-1 migration use. */
        const val GROUP_DPAD = "dpad"
        const val GROUP_FACE = "face"
    }
}
