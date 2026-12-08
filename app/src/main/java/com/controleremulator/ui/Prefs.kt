package com.controleremulator.ui

import android.content.Context
import android.content.SharedPreferences
import com.controleremulator.hid.ControllerType
import com.controleremulator.hid.OutputMode
import com.controleremulator.keymap.KeyMap
import com.controleremulator.layout.StickOriginMode

/**
 * Every user-tunable setting, in one place.
 *
 * Plain [SharedPreferences] rather than DataStore: the whole of it is a few
 * dozen numbers, it is read once per screen, and avoiding the dependency keeps
 * the build simple.
 *
 * The defaults are the ones argued for in the design doc. Stick radius, dead
 * zone and curve are all exposed because hand size and device size vary enough
 * that no single value is right for everyone.
 */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Fraction of the short screen edge used as stick travel radius. */
    var stickRadius: Float
        get() = sp.getFloat(KEY_STICK_RADIUS, DEFAULT_STICK_RADIUS)
        set(value) = sp.edit().putFloat(KEY_STICK_RADIUS, value.coerceIn(0.08f, 0.30f)).apply()

    /** Inner dead zone as a fraction of travel. */
    var deadzone: Float
        get() = sp.getFloat(KEY_DEADZONE, DEFAULT_DEADZONE)
        set(value) = sp.edit().putFloat(KEY_DEADZONE, value.coerceIn(0f, 0.40f)).apply()

    /** Response curve exponent. 1 is linear, higher gives finer control near centre. */
    var curve: Float
        get() = sp.getFloat(KEY_CURVE, DEFAULT_CURVE)
        set(value) = sp.edit().putFloat(KEY_CURVE, value.coerceIn(1f, 3f)).apply()

    /**
     * The old global stick-origin settings. Read only, and only by the one-time migration that
     * copies them into each layout; the mode now lives in the layout.
     */
    val leftStickMode: StickOriginMode
        get() = readMode(KEY_LEFT_MODE)

    val rightStickMode: StickOriginMode
        get() = readMode(KEY_RIGHT_MODE)

    /** Whether the legacy stick modes have been copied into the stored layouts. */
    var stickModesMigrated: Boolean
        get() = sp.getBoolean(KEY_STICK_MODES_MIGRATED, false)
        set(value) = sp.edit().putBoolean(KEY_STICK_MODES_MIGRATED, value).apply()

    var haptics: Boolean
        get() = sp.getBoolean(KEY_HAPTICS, true)
        set(value) = sp.edit().putBoolean(KEY_HAPTICS, value).apply()

    var opacity: Float
        get() = sp.getFloat(KEY_OPACITY, DEFAULT_OPACITY)
        set(value) = sp.edit().putFloat(KEY_OPACITY, value.coerceIn(0.15f, 1f)).apply()

    var sizeScale: Float
        get() = sp.getFloat(KEY_SIZE_SCALE, 1f)
        set(value) = sp.edit().putFloat(KEY_SIZE_SCALE, value.coerceIn(0.6f, 1.6f)).apply()

    /**
     * Whether triggers are also reported as digital buttons alongside the analog
     * axes. On by default because some hosts ignore the analog axes entirely;
     * off is the escape hatch when a game counts both and registers a double
     * press.
     */
    var digitalTriggers: Boolean
        get() = sp.getBoolean(KEY_DIGITAL_TRIGGERS, true)
        set(value) = sp.edit().putBoolean(KEY_DIGITAL_TRIGGERS, value).apply()

    var snapToGrid: Boolean
        get() = sp.getBoolean(KEY_SNAP, true)
        set(value) = sp.edit().putBoolean(KEY_SNAP, value).apply()

    /** Whether the pad sends gamepad input or key presses. */
    var outputMode: OutputMode
        get() {
            val raw = sp.getString(KEY_OUTPUT_MODE, null) ?: return OutputMode.GAMEPAD
            return runCatching { OutputMode.valueOf(raw) }.getOrDefault(OutputMode.GAMEPAD)
        }
        set(value) = sp.edit().putString(KEY_OUTPUT_MODE, value.name).apply()

    /** Which transport the service runs. Classic is the default so existing installs keep working untouched. */
    var controllerType: ControllerType
        get() {
            val raw = sp.getString(KEY_CONTROLLER_TYPE, null) ?: return ControllerType.CLASSIC
            return runCatching { ControllerType.valueOf(raw) }.getOrDefault(ControllerType.CLASSIC)
        }
        set(value) = sp.edit().putString(KEY_CONTROLLER_TYPE, value.name).apply()

    /** Xbox mode only: vibrate the phone when the game on the host rumbles the controller. */
    var gameRumble: Boolean
        get() = sp.getBoolean(KEY_GAME_RUMBLE, true)
        set(value) = sp.edit().putBoolean(KEY_GAME_RUMBLE, value).apply()

    var keyMap: KeyMap
        get() = KeyMap.fromJson(sp.getString(KEY_KEY_MAP, null))
        set(value) = sp.edit().putString(KEY_KEY_MAP, value.toJson()).apply()

    /**
     * The newest [com.controleremulator.hid.HidDescriptor.VERSION] the user has
     * been told about, so the re-pair notice shows once per descriptor change.
     */
    var notifiedDescriptorVersion: Int
        get() = sp.getInt(KEY_NOTIFIED_DESCRIPTOR, 0)
        set(value) = sp.edit().putInt(KEY_NOTIFIED_DESCRIPTOR, value).apply()

    private fun readMode(key: String): StickOriginMode {
        val raw = sp.getString(key, null) ?: return StickOriginMode.FLOATING
        return runCatching { StickOriginMode.valueOf(raw) }.getOrDefault(StickOriginMode.FLOATING)
    }

    companion object {
        const val DEFAULT_STICK_RADIUS = 0.17f
        const val DEFAULT_DEADZONE = 0.12f
        const val DEFAULT_CURVE = 1.0f
        const val DEFAULT_OPACITY = 0.55f

        private const val KEY_STICK_RADIUS = "stick_radius"
        private const val KEY_DEADZONE = "deadzone"
        private const val KEY_CURVE = "curve"
        private const val KEY_LEFT_MODE = "left_mode"
        private const val KEY_RIGHT_MODE = "right_mode"
        private const val KEY_STICK_MODES_MIGRATED = "stick_modes_migrated"
        private const val KEY_HAPTICS = "haptics"
        private const val KEY_OPACITY = "opacity"
        private const val KEY_SIZE_SCALE = "size_scale"
        private const val KEY_DIGITAL_TRIGGERS = "digital_triggers"
        private const val KEY_SNAP = "snap_to_grid"
        private const val KEY_OUTPUT_MODE = "output_mode"
        private const val KEY_KEY_MAP = "key_map"
        private const val KEY_CONTROLLER_TYPE = "controller_type"
        private const val KEY_GAME_RUMBLE = "game_rumble"
        private const val KEY_NOTIFIED_DESCRIPTOR = "notified_descriptor_version"
    }
}
