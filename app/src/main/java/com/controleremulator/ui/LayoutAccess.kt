package com.controleremulator.ui

import android.content.Context
import android.util.Log
import com.controleremulator.layout.LayoutPresets
import com.controleremulator.layout.LayoutStore
import com.controleremulator.layout.PadLayout
import com.controleremulator.layout.applyLegacyStickModes
import java.io.IOException

/**
 * Shared layout loading for the pad and the editor, so the two cannot drift
 * apart in what they consider "the current layout".
 */
internal object LayoutAccess {

    private const val TAG = "LayoutAccess"

    /**
     * The layout the user is currently on, falling back through: the saved
     * active id, then the Modern preset, then a freshly built Modern preset.
     * Always returns something — a pad with no layout is a dead screen.
     */
    fun loadActive(context: Context): Pair<LayoutStore, PadLayout> {
        val store = LayoutStore(context)
        // Writing the presets can fail (no space, for instance). That must not
        // take the pad down: the fallback chain below still yields a usable
        // layout from memory.
        try {
            store.ensurePresets()
        } catch (e: IOException) {
            Log.w(TAG, "Could not write presets", e)
        }
        migrateStickModes(Prefs(context), store)
        val id = store.activeId ?: LayoutPresets.MODERN_ID
        val layout = store.loadOrNull(id)
            ?: store.loadOrNull(LayoutPresets.MODERN_ID)
            ?: LayoutPresets.modern()
        return store to layout
    }

    /**
     * Stick origin mode used to be one global setting per side; it now belongs to each layout.
     * Once, copy the old setting into every stored layout so nobody's sticks change behaviour.
     * The flag is only set when every layout was written, so a failed save is retried next time.
     */
    private fun migrateStickModes(prefs: Prefs, store: LayoutStore) {
        if (prefs.stickModesMigrated) return
        var allSaved = true
        for (layout in store.list()) {
            applyLegacyStickModes(layout, prefs.leftStickMode, prefs.rightStickMode)
            try {
                store.save(layout)
            } catch (e: IOException) {
                Log.w(TAG, "Could not migrate stick modes for ${layout.id}", e)
                allSaved = false
            }
        }
        if (allSaved) prefs.stickModesMigrated = true
    }
}
