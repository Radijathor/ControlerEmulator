package com.controleremulator.ui

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.text.InputType
import android.view.WindowManager
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.controleremulator.R
import com.controleremulator.databinding.ActivityEditorBinding
import com.controleremulator.editor.EditOps
import com.controleremulator.editor.EditorSurfaceView
import com.controleremulator.hid.PadButton
import com.controleremulator.layout.Direction
import com.controleremulator.layout.ElementType
import com.controleremulator.layout.LayoutJson
import com.controleremulator.layout.LayoutNaming
import com.controleremulator.layout.LayoutPresets
import com.controleremulator.layout.LayoutStore
import com.controleremulator.layout.PadElement
import com.controleremulator.layout.PadLayout
import com.controleremulator.layout.StickOriginMode
import com.controleremulator.layout.StickSide
import java.io.IOException
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Layout editor. Explicitly a separate screen from the pad, because editing and
 * playing cannot share the same touches.
 *
 * Changes autosave: a layout someone spent time arranging must not be losable,
 * which the design lists as an anti-goal.
 */
class EditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityEditorBinding
    private lateinit var editor: EditorSurfaceView
    private lateinit var prefs: Prefs
    private lateinit var store: LayoutStore

    /** So a persistent save failure reports once rather than on every gesture. */
    private var saveFailureReported = false

    /** Set while the panel is filled from the model, so its listeners do not echo back as edits. */
    private var panelUpdating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        binding = ActivityEditorBinding.inflate(layoutInflater)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(binding.root)

        editor = EditorSurfaceView(this)
        binding.padContainer.addView(editor)

        val (loadedStore, layout) = LayoutAccess.loadActive(this)
        store = loadedStore

        editor.opacityScale = prefs.opacity / Prefs.DEFAULT_OPACITY
        editor.snapToGrid = prefs.snapToGrid
        editor.layout = layout

        editor.onLayoutChanged = {
            saveQuietly(it)
            refreshPanel()
        }
        editor.onHistoryChanged = { refreshHistoryButtons() }
        editor.onSelectionChanged = { refreshPanel() }

        wireToolbar()
        refreshHistoryButtons()
        refreshSnapLabel()
        wirePanel()
        refreshPanel()
        goImmersive()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    override fun onPause() {
        super.onPause()
        // Belt and braces: autosave already fires per gesture, but leaving this
        // screen must never be the moment work is lost.
        editor.editedLayout?.let { saveQuietly(it) }
    }

    /**
     * Autosave fires once per gesture, so a failure must neither crash the
     * editor nor bury the screen in toasts. Report it once per visit and keep
     * going; the in-memory layout is still intact and editable.
     */
    private fun saveQuietly(layout: PadLayout) {
        try {
            store.save(layout)
            saveFailureReported = false
        } catch (e: IOException) {
            Log.w(TAG, "Could not save layout ${layout.id}", e)
            if (!saveFailureReported) {
                saveFailureReported = true
                Toast.makeText(this, R.string.layout_save_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    // ------------------------------------------------------------- toolbar

    private fun wireToolbar() {
        binding.btnUndo.setOnClickListener { editor.undo() }
        binding.btnRedo.setOnClickListener { editor.redo() }
        binding.btnMirror.setOnClickListener { editor.mirror() }
        binding.btnDone.setOnClickListener { finish() }

        binding.btnSnap.setOnClickListener {
            prefs.snapToGrid = !prefs.snapToGrid
            editor.snapToGrid = prefs.snapToGrid
            refreshSnapLabel()
        }

        binding.btnLayouts.setOnClickListener { showLayoutsMenu() }
    }

    private fun refreshHistoryButtons() {
        binding.btnUndo.isEnabled = editor.canUndo
        binding.btnRedo.isEnabled = editor.canRedo
    }

    private fun refreshSnapLabel() {
        binding.btnSnap.alpha = if (prefs.snapToGrid) 1f else 0.45f
    }

    // ------------------------------------------------------------ layouts menu

    /** What the editor is editing is always the active layout, so these act on [PadLayout] by its id. */
    private fun showLayoutsMenu() {
        val current = editor.editedLayout ?: return
        val builtIn = LayoutPresets.isPreset(current.id)
        val items = mutableListOf<Pair<Int, () -> Unit>>()
        items += R.string.layouts_menu_switch to { showSwitchDialog() }
        items += R.string.layouts_menu_save_as to { promptSaveAsNew() }
        items += R.string.layouts_menu_colours to { showColoursDialog() }
        if (!builtIn) {
            items += R.string.layouts_menu_rename to { promptRename() }
            items += R.string.layouts_menu_delete to { confirmDelete() }
        } else {
            items += R.string.layouts_menu_reset to { confirmResetToPreset() }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.action_layouts)
            .setItems(items.map { getString(it.first) }.toTypedArray()) { _, which -> items[which].second() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSwitchDialog() {
        val current = editor.editedLayout ?: return
        LayoutPicker.show(this, store, current.id) { picked ->
            if (picked.id == current.id) return@show
            // Autosave already runs per gesture; this just makes sure nothing is in flight.
            saveQuietly(current)
            val loaded = store.loadOrNull(picked.id)
            if (loaded == null) {
                Toast.makeText(this, R.string.layouts_load_failed, Toast.LENGTH_SHORT).show()
                return@show
            }
            store.activeId = loaded.id
            openInEditor(loaded)
        }
    }

    private fun promptSaveAsNew() {
        val current = editor.editedLayout ?: return
        promptForName(R.string.layouts_save_as_title, LayoutNaming.defaultCopyName(current.name)) { name ->
            saveQuietly(current)
            val copy = current.deepCopy(newId = store.newId(), newName = name)
            try {
                store.save(copy)
            } catch (e: IOException) {
                Log.w(TAG, "Could not save layout copy", e)
                Toast.makeText(this, R.string.layout_save_failed, Toast.LENGTH_LONG).show()
                return@promptForName
            }
            store.activeId = copy.id
            openInEditor(copy)
        }
    }

    private fun promptRename() {
        val current = editor.editedLayout ?: return
        if (LayoutPresets.isPreset(current.id)) return
        promptForName(R.string.layouts_rename_title, current.name) { name ->
            // Edit through the editor so the working copy and the saved file agree on the name.
            editor.applyEdit { it.name = name }
        }
    }

    private fun confirmDelete() {
        val current = editor.editedLayout ?: return
        if (LayoutPresets.isPreset(current.id)) return
        AlertDialog.Builder(this)
            .setTitle(R.string.layouts_delete_title)
            .setMessage(getString(R.string.layouts_delete_message, current.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.layouts_delete_confirm) { _, _ ->
                val nextId = LayoutNaming.activeIdAfterDelete(current.id, store.activeId)
                if (!store.delete(current.id)) {
                    Toast.makeText(this, R.string.layout_save_failed, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                store.activeId = nextId
                val next = store.loadOrNull(nextId)
                    ?: store.loadOrNull(LayoutPresets.MODERN_ID)
                    ?: LayoutPresets.modern()
                openInEditor(next)
            }
            .show()
    }

    /** Loads [layout] into the editor. Assigning it clears the undo history and selection. */
    private fun openInEditor(layout: PadLayout) {
        editor.layout = layout
        refreshHistoryButtons()
        refreshPanel()
    }

    private fun promptForName(titleRes: Int, initial: String, onName: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            setSelection(text.length)
            hint = getString(R.string.layouts_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val holder = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setView(holder)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.action_save, null)
            .create()
        dialog.setOnShowListener {
            // Set here rather than in the builder so a blank name keeps the dialog open.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = LayoutNaming.cleanName(input.text)
                if (name == null) {
                    input.error = getString(R.string.layouts_name_hint)
                } else {
                    dialog.dismiss()
                    onName(name)
                }
            }
        }
        dialog.show()
    }

    /**
     * Background / button colour picker. The pad behind it previews live (no dim, no history, no
     * save); Apply commits both colours as one undo step, Cancel puts the old ones back.
     */
    private fun showColoursDialog() {
        val current = editor.editedLayout ?: return
        val startBg = current.backgroundColor
        val startBtn = current.buttonColor
        var bg = startBg
        var btn = startBtn
        var editingBackground = true
        // Hue 0..360, saturation and value 0..1 of the colour being edited.
        val hsv = floatArrayOf(0f, 0.8f, 0.5f)
        var syncing = false
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val status = TextView(this)
        val hueBar = SeekBar(this).apply { max = 360 }
        val valBar = SeekBar(this).apply { max = 100 }

        fun target(): Int? = if (editingBackground) bg else btn

        fun syncControls() {
            syncing = true
            val c = target()
            if (c != null) AndroidColor.colorToHSV(c, hsv)
            hueBar.progress = hsv[0].roundToInt()
            valBar.progress = (hsv[2] * 100f).roundToInt()
            status.text = if (c == null) getString(R.string.colours_is_default) else LayoutJson.colorToHex(c)
            syncing = false
        }

        fun setTarget(c: Int?) {
            if (editingBackground) bg = c else btn = c
            editor.previewColours(bg, btn)
            syncControls()
        }

        val toggle = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            val rbBg = RadioButton(this@EditorActivity).apply {
                id = View.generateViewId()
                setText(R.string.colours_target_background)
            }
            val rbBtn = RadioButton(this@EditorActivity).apply {
                id = View.generateViewId()
                setText(R.string.colours_target_buttons)
            }
            addView(rbBg)
            addView(rbBtn)
            check(rbBg.id)
            setOnCheckedChangeListener { _, id ->
                editingBackground = id == rbBg.id
                syncControls()
            }
        }

        fun swatchRow(from: Int, to: Int) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for (i in from until to) {
                val color = COLOUR_SWATCHES[i]
                val v = View(this@EditorActivity).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(color)
                        setStroke(dp(1), 0x66808080)
                    }
                    setOnClickListener {
                        // A swatch sets the colour and the sliders follow it, keeping its saturation.
                        setTarget(color)
                    }
                }
                addView(v, LinearLayout.LayoutParams(dp(34), dp(34)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
        }

        val defaultButton = Button(this).apply {
            setText(R.string.colours_default)
            setOnClickListener { setTarget(null) }
        }

        fun onSlider(fromUser: Boolean) {
            if (!fromUser || syncing) return
            // Moving a slider off the default or off a grey needs some saturation to show anything.
            if (target() == null || hsv[1] < MIN_PICKER_SATURATION) hsv[1] = DEFAULT_PICKER_SATURATION
            hsv[0] = hueBar.progress.toFloat().coerceIn(0f, 359.9f)
            hsv[2] = valBar.progress / 100f
            val c = AndroidColor.HSVToColor(hsv)
            if (editingBackground) bg = c else btn = c
            editor.previewColours(bg, btn)
            syncing = true
            status.text = LayoutJson.colorToHex(c)
            syncing = false
        }
        val sliderListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) = onSlider(fromUser)
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        }
        hueBar.setOnSeekBarChangeListener(sliderListener)
        valBar.setOnSeekBarChangeListener(sliderListener)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(toggle)
            // The current value and its per-target Default sit near the top, so they are never
            // scrolled out of a short landscape dialog.
            addView(LinearLayout(this@EditorActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(defaultButton)
            })
            addView(swatchRow(0, COLOUR_SWATCHES.size / 2))
            addView(swatchRow(COLOUR_SWATCHES.size / 2, COLOUR_SWATCHES.size))
            addView(TextView(this@EditorActivity).apply { setText(R.string.colours_hue) })
            addView(hueBar)
            addView(TextView(this@EditorActivity).apply { setText(R.string.colours_brightness) })
            addView(valBar)
        }
        syncControls()

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.colours_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(android.R.string.cancel) { _, _ -> editor.previewColours(startBg, startBtn) }
            .setPositiveButton(R.string.colours_apply) { _, _ ->
                editor.applyColours(startBg, startBtn, bg, btn)
                refreshHistoryButtons()
                refreshPanel()
            }
            // Both colours back to the built-in look in one tap, committed as one undoable step.
            .setNeutralButton(R.string.colours_reset_all) { _, _ ->
                editor.applyColours(startBg, startBtn, null, null)
                refreshHistoryButtons()
                refreshPanel()
            }
            .setOnCancelListener { editor.previewColours(startBg, startBtn) }
            .create()
        dialog.setOnShowListener {
            dialog.window?.apply {
                setDimAmount(0f)
                // Narrow and on the right, so the left half of the pad shows the live preview.
                val screenW = resources.displayMetrics.widthPixels
                setLayout((screenW * 0.5f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
                setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
            }
        }
        dialog.show()
    }

    private fun confirmResetToPreset() {
        val id = editor.editedLayout?.id ?: return
        if (!LayoutPresets.isPreset(id)) {
            Toast.makeText(this, R.string.reset_not_builtin, Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.reset_title)
            .setMessage(R.string.reset_body)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.reset_confirm) { _, _ ->
                val default = LayoutPresets.byId(id) ?: return@setPositiveButton
                // One undoable step, so a reset can be taken back like any other edit.
                // Autosave stores the result through onLayoutChanged.
                editor.replaceUndoable(default)
                refreshHistoryButtons()
                refreshPanel()
            }
            .show()
    }

    // ------------------------------------------------------ selection panel

    /**
     * The panel covers geometry, touch behaviour and, for sticks, on/off and origin mode (which
     * lives in the layout, so each layout keeps its own stick setup). Dead zone and curve stay in
     * Settings.
     */
    private fun wirePanel() {
        binding.switchGroup.setOnCheckedChangeListener { _, checked ->
            if (!panelUpdating) editor.setGroupMode(checked)
        }
        binding.switchDiagonals.setOnCheckedChangeListener { _, checked ->
            if (!panelUpdating) editor.setDiagonals(checked)
        }
        binding.btnVisible.setOnClickListener { editor.toggleVisible() }
        binding.switchStickOn.setOnCheckedChangeListener { _, checked ->
            if (!panelUpdating) editor.setStickOn(checked)
        }
        binding.groupStickMode.setOnCheckedChangeListener { _, id ->
            if (panelUpdating) return@setOnCheckedChangeListener
            editor.setStickMode(
                if (id == binding.radioModeOnly.id) StickOriginMode.FIXED
                else if (binding.switchFollow.isChecked) StickOriginMode.FOLLOWING else StickOriginMode.FLOATING,
            )
        }
        binding.switchFollow.setOnCheckedChangeListener { _, checked ->
            if (!panelUpdating) editor.setStickMode(if (checked) StickOriginMode.FOLLOWING else StickOriginMode.FLOATING)
        }
        binding.btnResetZone.setOnClickListener { editor.resetZone() }
        binding.btnSizeMinus.setOnClickListener { editor.stepSize(1f / EditOps.STEP) }
        binding.btnSizePlus.setOnClickListener { editor.stepSize(EditOps.STEP) }

        wireSlider(
            binding.seekSize,
            onValue = { p ->
                val pct = (SIZE_MIN_PERCENT + p) / 100f
                editor.previewSizePercent(pct)
                binding.textSizePercent.text = getString(R.string.editor_size_percent, SIZE_MIN_PERCENT + p)
            },
        )
        wireSlider(
            binding.seekOpacity,
            onValue = { p ->
                val v = (OPACITY_MIN_PERCENT + p) / 100f
                editor.previewEdit { els -> for (e in els) e.opacity = v }
                binding.textOpacity.text = getString(R.string.editor_opacity, OPACITY_MIN_PERCENT + p)
            },
        )
        wireSlider(
            binding.seekReach,
            onValue = { p ->
                val v = 1f + p / 100f
                editor.previewEdit { els -> for (e in els) e.reach = v }
                binding.textReach.text = getString(R.string.editor_touch_area, v)
            },
        )
    }

    /**
     * One drag is one undo step: the editor snapshots on the first change and saves when the
     * finger lifts. Changes that arrive without a touch (keyboard, accessibility) are a step each.
     */
    private fun wireSlider(bar: SeekBar, onValue: (Int) -> Unit) {
        var tracking = false
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(s: SeekBar) {
                tracking = true
                editor.beginSliderEdit()
            }

            override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser || panelUpdating) return
                if (tracking) {
                    onValue(progress)
                } else {
                    editor.beginSliderEdit()
                    onValue(progress)
                    editor.endSliderEdit()
                }
            }

            override fun onStopTrackingTouch(s: SeekBar) {
                tracking = false
                editor.endSliderEdit()
            }
        })
    }

    /** Rebuilds the panel from the editor's current selection and docks it. */
    private fun refreshPanel() {
        val el = editor.selectedElement
        if (el == null) {
            binding.selectionPanel.visibility = View.GONE
            binding.textHint.visibility = View.VISIBLE
            binding.textHint.setText(R.string.editor_hint_idle)
            return
        }
        binding.textHint.visibility = View.GONE
        binding.selectionPanel.visibility = View.VISIBLE
        val groupActive = editor.groupActive

        panelUpdating = true
        binding.panelTitle.text = titleFor(el, groupActive)

        binding.switchGroup.visibility = if (el.group != null) View.VISIBLE else View.GONE
        binding.switchGroup.isChecked = groupActive

        val single = !groupActive
        val ref = if (single) editor.sizeReference(el) else null
        val showSlider = single && ref != null
        binding.seekSize.visibility = if (showSlider) View.VISIBLE else View.GONE
        binding.textSizePercent.visibility = if (showSlider) View.VISIBLE else View.GONE
        if (ref != null) {
            val pct = (EditOps.percentOf(el, ref) * 100f).roundToInt()
            binding.seekSize.progress = (pct - SIZE_MIN_PERCENT).coerceIn(0, binding.seekSize.max)
            binding.textSizePercent.text = getString(R.string.editor_size_percent, pct)
        }

        val opacityPct = (el.opacity * 100f).roundToInt()
        binding.seekOpacity.progress = (opacityPct - OPACITY_MIN_PERCENT).coerceIn(0, binding.seekOpacity.max)
        binding.textOpacity.text = getString(R.string.editor_opacity, opacityPct)
        binding.seekReach.progress = ((el.reach - 1f) * 100f).roundToInt().coerceIn(0, binding.seekReach.max)
        binding.textReach.text = getString(R.string.editor_touch_area, el.reach)

        val stick = el.type == ElementType.STICK
        // A stick has its own on/off switch in the zone rows, so Hide/Show would be a second control for it.
        binding.btnVisible.visibility = if (stick) View.GONE else View.VISIBLE
        binding.btnVisible.setText(if (el.visible) R.string.editor_hide else R.string.editor_show)

        val dpad = el.type == ElementType.DPAD_BUTTON
        binding.switchDiagonals.visibility = if (dpad) View.VISIBLE else View.GONE
        binding.switchDiagonals.isChecked = el.diagonals

        binding.rowZone.visibility = if (stick && single) View.VISIBLE else View.GONE
        val zoneMode = el.originMode != StickOriginMode.FIXED
        binding.switchStickOn.isChecked = el.visible
        binding.groupStickMode.check(if (zoneMode) binding.radioModeZone.id else binding.radioModeOnly.id)
        binding.rowZoneOptions.visibility = if (zoneMode) View.VISIBLE else View.GONE
        binding.switchFollow.isChecked = el.originMode == StickOriginMode.FOLLOWING
        panelUpdating = false

        dock()
    }

    /**
     * The editor is a full-screen landscape canvas, so a fixed bottom panel would cover the
     * sticks. Put it on the side away from the selection: top when the selection is in the
     * lower half, bottom otherwise. At the top it must clear the toolbar.
     */
    private fun dock() {
        val d = resources.displayMetrics.density
        // Dock in the corner diagonally opposite the selection, and only half the
        // screen wide. Full-width docking covered the selection's neighbours, which
        // are exactly what you need to see while sizing it (does A now crowd X?).
        val fy = editor.selectionCentreFraction() ?: 0.5f
        val fx = editor.selectionCentreFractionX() ?: 0.5f
        val atTop = fy > 0.5f
        val atLeft = fx > 0.5f
        val lp = binding.selectionPanel.layoutParams as FrameLayout.LayoutParams
        val toolbarLp = binding.toolbar.layoutParams as FrameLayout.LayoutParams
        val screenW = resources.displayMetrics.widthPixels
        val margin = (12 * d).toInt()
        lp.gravity = (if (atTop) Gravity.TOP else Gravity.BOTTOM) or (if (atLeft) Gravity.START else Gravity.END)
        lp.width = min(screenW / 2 - margin, (PANEL_MAX_WIDTH_DP * d).toInt())
        lp.topMargin = if (atTop) toolbarLp.topMargin + binding.toolbar.height + (4 * d).toInt() else 0
        lp.bottomMargin = if (atTop) 0 else (8 * d).toInt()
        lp.marginStart = margin
        lp.marginEnd = margin
        binding.selectionPanel.layoutParams = lp
    }

    private fun titleFor(e: PadElement, groupActive: Boolean): String {
        if (groupActive) {
            return getString(
                when (e.group) {
                    PadLayout.GROUP_DPAD -> R.string.editor_title_dpad_all
                    PadLayout.GROUP_FACE -> R.string.editor_title_face_all
                    else -> R.string.editor_title_group
                },
            )
        }
        return when (e.type) {
            ElementType.STICK -> getString(
                if (e.side == StickSide.LEFT) R.string.editor_title_left_stick else R.string.editor_title_right_stick,
            )
            ElementType.DPAD_BUTTON -> getString(
                when (e.direction) {
                    Direction.NORTH -> R.string.editor_title_dpad_up
                    Direction.SOUTH -> R.string.editor_title_dpad_down
                    Direction.WEST -> R.string.editor_title_dpad_left
                    Direction.EAST -> R.string.editor_title_dpad_right
                    else -> R.string.editor_title_group
                },
            )
            ElementType.BUTTON -> e.label ?: PadButton.nameOf(e.binding)
            // Legacy types are migrated away on load.
            ElementType.DPAD_AREA, ElementType.BUTTON_CLUSTER -> getString(R.string.editor_title_button)
        }
    }

    private fun goImmersive() {
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private companion object {
        const val TAG = "EditorActivity"
        const val PANEL_MAX_WIDTH_DP = 520
        const val SIZE_MIN_PERCENT = 40
        const val OPACITY_MIN_PERCENT = 15
        const val DEFAULT_PICKER_SATURATION = 0.8f
        const val MIN_PICKER_SATURATION = 0.05f

        /** Twelve presets: six lights/neutrals/darks, six hues. Opaque ARGB. */
        val COLOUR_SWATCHES = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFFB0B5BF.toInt(), 0xFF5A6070.toInt(), 0xFF1B1E26.toInt(), 0xFF000000.toInt(), 0xFFF2E3C6.toInt(),
            0xFFE53935.toInt(), 0xFFFB8C00.toInt(), 0xFFFDD835.toInt(), 0xFF43A047.toInt(), 0xFF1E88E5.toInt(), 0xFF8E24AA.toInt(),
        )
    }
}
