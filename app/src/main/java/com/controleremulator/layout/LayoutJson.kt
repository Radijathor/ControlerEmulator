package com.controleremulator.layout

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** The file is not a layout this build can read, for a reason other than schema. */
class LayoutFormatException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The file declares a schema version this build does not understand. */
class UnsupportedSchemaException(val found: Int, val supported: Int) : IOException(
    if (found > supported) {
        "Layout was saved by a newer version of the app (schema $found, this build reads $supported)."
    } else {
        "Layout uses an unknown schema ($found, this build reads $supported)."
    },
)

/**
 * JSON (de)serialisation for [PadLayout] using the platform `org.json`.
 *
 * Unknown keys are ignored and missing optional keys fall back to the model
 * defaults, so adding a field later does not need a schema bump. A schema bump is
 * for changes that cannot be read by older code; add a migration branch in
 * [fromJson] when that happens.
 */
object LayoutJson {

    fun encode(layout: PadLayout): String = toJson(layout).toString(2)

    fun decode(text: String): PadLayout = try {
        fromJson(JSONObject(text))
    } catch (e: JSONException) {
        throw LayoutFormatException("Layout file is not valid JSON: ${e.message}", e)
    }

    fun toJson(layout: PadLayout): JSONObject {
        val root = JSONObject()
        root.put("schema", PadLayout.SCHEMA_VERSION)
        root.put("id", layout.id)
        root.put("name", layout.name)
        root.put("designedAspect", layout.designedAspect.toDouble())
        val arr = JSONArray()
        for (e in layout.elements) arr.put(elementToJson(e))
        root.put("elements", arr)
        layout.backgroundColor?.let { root.put("backgroundColor", colorToHex(it)) }
        layout.buttonColor?.let { root.put("buttonColor", colorToHex(it)) }
        return root
    }

    /** "#RRGGBB" (alpha dropped). */
    fun colorToHex(color: Int): String = String.format("#%06X", color and 0xFFFFFF)

    /** Parses "#RRGGBB" to an opaque ARGB int; anything else is null. */
    fun parseColor(text: String?): Int? {
        if (text == null || text.length != 7 || text[0] != '#') return null
        val rgb = text.substring(1).toIntOrNull(16) ?: return null
        if (text[1] == '-' || text[1] == '+') return null
        return rgb or (0xFF shl 24)
    }

    private fun optColor(root: JSONObject, key: String): Int? =
        if (root.has(key) && !root.isNull(key)) parseColor(root.opt(key) as? String) else null

    fun fromJson(root: JSONObject): PadLayout {
        val schema = root.optInt("schema", -1)
        if (schema < 1 || schema > PadLayout.SCHEMA_VERSION) {
            throw UnsupportedSchemaException(schema, PadLayout.SCHEMA_VERSION)
        }
        try {
            val elements = mutableListOf<PadElement>()
            val arr = root.getJSONArray("elements")
            for (i in 0 until arr.length()) elements.add(elementFromJson(arr.getJSONObject(i)))
            val decoded = PadLayout(
                id = root.getString("id"),
                name = root.optString("name", "Layout"),
                designedAspect = root.optDouble("designedAspect", 2.0).toFloat(),
                elements = elements,
                schema = schema,
                backgroundColor = optColor(root, "backgroundColor"),
                buttonColor = optColor(root, "buttonColor"),
            )
            // Schema 1 had one cluster and one d-pad element; split them so the runtime only sees schema 2.
            return if (schema < PadLayout.SCHEMA_VERSION) LayoutMigration.splitLegacy(decoded) else decoded
        } catch (e: JSONException) {
            throw LayoutFormatException("Layout file is malformed: ${e.message}", e)
        }
    }

    private fun elementToJson(e: PadElement): JSONObject {
        val o = JSONObject()
        o.put("id", e.id)
        o.put("type", e.type.name)
        o.put("cx", e.cx.toDouble())
        o.put("cy", e.cy.toDouble())
        o.put("rx", e.rx.toDouble())
        o.put("ry", e.ry.toDouble())
        o.put("shape", e.shape.name)
        o.put("reach", e.reach.toDouble())
        o.put("visible", e.visible)
        o.put("opacity", e.opacity.toDouble())
        o.put("binding", e.binding)
        val db = JSONObject()
        for ((k, v) in e.directionBindings) db.put(k, v)
        o.put("directionBindings", db)
        if (e.label != null) o.put("label", e.label)
        o.put("diagonals", e.diagonals)
        o.put("side", e.side.name)
        o.put("originMode", e.originMode.name)
        o.put("deadzone", e.deadzone.toDouble())
        o.put("saturation", e.saturation.toDouble())
        o.put("curve", e.curve.toDouble())
        o.put("clickBinding", e.clickBinding)
        if (e.direction != null) o.put("direction", e.direction)
        if (e.group != null) o.put("group", e.group)
        e.zone?.let {
            o.put(
                "zone",
                JSONObject()
                    .put("left", it.left.toDouble())
                    .put("top", it.top.toDouble())
                    .put("right", it.right.toDouble())
                    .put("bottom", it.bottom.toDouble()),
            )
        }
        return o
    }

    private fun elementFromJson(o: JSONObject): PadElement {
        val bindings = mutableMapOf<String, Int>()
        val db = o.optJSONObject("directionBindings")
        if (db != null) {
            val keys = db.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                bindings[k] = db.getInt(k)
            }
        }
        val d = PadElement(id = "", type = ElementType.BUTTON, cx = 0f, cy = 0f, rx = 0f, ry = 0f)
        return PadElement(
            id = o.getString("id"),
            type = enumOf<ElementType>(o.getString("type"))
                ?: throw LayoutFormatException("Unknown element type '${o.getString("type")}'"),
            cx = o.getDouble("cx").toFloat(),
            cy = o.getDouble("cy").toFloat(),
            rx = o.getDouble("rx").toFloat(),
            ry = o.getDouble("ry").toFloat(),
            shape = enumOf<HitShape>(o.optString("shape")) ?: d.shape,
            reach = o.optDouble("reach", d.reach.toDouble()).toFloat(),
            visible = o.optBoolean("visible", d.visible),
            opacity = o.optDouble("opacity", d.opacity.toDouble()).toFloat(),
            binding = o.optInt("binding", d.binding),
            directionBindings = bindings,
            label = if (o.has("label") && !o.isNull("label")) o.getString("label") else null,
            diagonals = o.optBoolean("diagonals", d.diagonals),
            side = enumOf<StickSide>(o.optString("side")) ?: d.side,
            originMode = enumOf<StickOriginMode>(o.optString("originMode")) ?: d.originMode,
            deadzone = o.optDouble("deadzone", d.deadzone.toDouble()).toFloat(),
            saturation = o.optDouble("saturation", d.saturation.toDouble()).toFloat(),
            curve = o.optDouble("curve", d.curve.toDouble()).toFloat(),
            clickBinding = o.optInt("clickBinding", d.clickBinding),
            direction = if (o.has("direction") && !o.isNull("direction")) o.getString("direction") else null,
            group = if (o.has("group") && !o.isNull("group")) o.getString("group") else null,
            zone = o.optJSONObject("zone")?.let {
                Zone(
                    it.getDouble("left").toFloat(),
                    it.getDouble("top").toFloat(),
                    it.getDouble("right").toFloat(),
                    it.getDouble("bottom").toFloat(),
                )
            },
        )
    }

    private inline fun <reified T : Enum<T>> enumOf(name: String): T? =
        enumValues<T>().firstOrNull { it.name == name }
}

/**
 * Owns the `filesDir/layouts/` directory (one `<id>.json` per layout) and the id of
 * the active layout, kept in the `"layouts"` SharedPreferences file.
 *
 * Writes go to a temp file and are renamed into place, so a crash mid-save cannot
 * truncate a layout the user spent time arranging. All methods do disk IO: call
 * them off the UI thread when the layout is large or the device is slow (they are
 * a few kilobytes in practice).
 */
class LayoutStore(context: Context) {

    private val dir = File(context.applicationContext.filesDir, DIR_NAME)
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Files that failed to load during the last [list] call, as "file: reason". */
    var lastListErrors: List<String> = emptyList()
        private set

    var activeId: String?
        get() = prefs.getString(KEY_ACTIVE, null)
        set(value) {
            prefs.edit().apply {
                if (value == null) remove(KEY_ACTIVE) else putString(KEY_ACTIVE, value)
            }.apply()
        }

    @Throws(IOException::class)
    fun save(layout: PadLayout) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create ${dir.path}")
        val target = fileFor(layout.id)
        val tmp = File(dir, target.name + ".tmp")
        tmp.writeText(LayoutJson.encode(layout), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            // Some filesystems refuse to rename over an existing file.
            if (target.exists() && !target.delete()) throw IOException("Cannot replace ${target.name}")
            if (!tmp.renameTo(target)) throw IOException("Cannot write ${target.name}")
        }
    }

    /** Throws [UnsupportedSchemaException] / [LayoutFormatException] / IOException. */
    @Throws(IOException::class)
    fun load(id: String): PadLayout {
        val f = fileFor(id)
        if (!f.isFile) throw IOException("No layout with id '$id'")
        return LayoutJson.decode(f.readText(Charsets.UTF_8))
    }

    /** Null when the layout is missing or unreadable. */
    fun loadOrNull(id: String): PadLayout? = try {
        load(id)
    } catch (e: IOException) {
        null
    }

    /** All readable layouts sorted by name. Unreadable files are skipped and reported in [lastListErrors]. */
    fun list(): List<PadLayout> {
        val errors = mutableListOf<String>()
        val result = mutableListOf<PadLayout>()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: emptyArray()
        for (f in files) {
            try {
                result.add(LayoutJson.decode(f.readText(Charsets.UTF_8)))
            } catch (e: IOException) {
                errors.add("${f.name}: ${e.message}")
            }
        }
        lastListErrors = errors
        return result.sortedBy { it.name.lowercase() }
    }

    fun delete(id: String): Boolean {
        val f = fileFor(id)
        val ok = !f.exists() || f.delete()
        if (ok && activeId == id) activeId = null
        return ok
    }

    fun exists(id: String): Boolean = fileFor(id).isFile

    /** Writes any missing built-in preset, and picks an active layout if none is set. Never overwrites. */
    fun ensurePresets() {
        for (preset in LayoutPresets.all()) {
            if (!exists(preset.id)) save(preset)
        }
        val active = activeId
        if (active == null || !exists(active)) activeId = LayoutPresets.MODERN_ID
    }

    /** Overwrites a built-in preset with its pristine definition ("reset to preset"). */
    fun restorePreset(id: String): PadLayout? {
        val preset = LayoutPresets.byId(id) ?: return null
        save(preset)
        return preset
    }

    /** A new, unused id for a duplicated or created layout. */
    fun newId(): String {
        while (true) {
            val id = "layout-" + java.lang.Long.toString(System.currentTimeMillis(), 36) +
                java.lang.Integer.toString((Math.random() * 1296).toInt(), 36)
            if (!exists(id)) return id
        }
    }

    private fun fileFor(id: String): File {
        // Ids come from our own code, but keep the filename safe regardless.
        val safe = id.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.')
        require(safe.isNotEmpty()) { "Empty layout id" }
        return File(dir, "$safe.json")
    }

    companion object {
        const val DIR_NAME = "layouts"
        const val PREFS_NAME = "layouts"
        private const val KEY_ACTIVE = "active_id"
    }
}
