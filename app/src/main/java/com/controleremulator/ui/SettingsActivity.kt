package com.controleremulator.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.controleremulator.R
import com.controleremulator.databinding.ActivitySettingsBinding
import com.controleremulator.hid.ControllerType
import com.controleremulator.hid.HidCapability
import com.controleremulator.hid.OutputMode
import com.controleremulator.layout.LayoutStore

/**
 * Every tunable in one place.
 *
 * The numeric settings exist because hand size and device size vary enough that
 * no single dead zone or stick radius is right for everyone; they are not
 * decoration.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: Prefs
    private lateinit var store: LayoutStore

    /** Generated radio button id to layout id. */
    private val layoutIds = mutableMapOf<Int, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        store = LayoutStore(this).apply { ensurePresets() }

        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        bindControllerType()
        bindOutputMode()
        buildLayoutChoices()
        bindSliders()
        bindSwitches()
        showDiagnostics()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // -------------------------------------------------------- controller type

    // The service picks the new transport the next time the Connect screen binds to it.
    private fun bindControllerType() {
        fun checkFor(type: ControllerType) {
            binding.groupControllerType.check(
                if (type == ControllerType.XBOX_BLE) binding.controllerXbox.id else binding.controllerGeneric.id,
            )
        }
        checkFor(prefs.controllerType)
        binding.groupControllerType.setOnCheckedChangeListener { _, id ->
            val chosen =
                if (id == binding.controllerXbox.id) ControllerType.XBOX_BLE else ControllerType.CLASSIC
            if (chosen == prefs.controllerType) return@setOnCheckedChangeListener
            ControllerTypeUi.confirmSwitch(
                this, chosen,
                onConfirm = { prefs.controllerType = chosen },
                onCancel = { checkFor(prefs.controllerType) },
            )
        }
    }

    // -------------------------------------------------------- output mode

    // No transport here: the Connect and Pad screens apply prefs when they resume.
    private fun bindOutputMode() {
        binding.groupOutputMode.check(
            if (prefs.outputMode == OutputMode.KEYBOARD) binding.outputKeyboard.id else binding.outputGamepad.id,
        )
        binding.groupOutputMode.setOnCheckedChangeListener { _, id ->
            prefs.outputMode =
                if (id == binding.outputKeyboard.id) OutputMode.KEYBOARD else OutputMode.GAMEPAD
        }
        binding.btnKeyBindings.setOnClickListener {
            startActivity(Intent(this, KeyBindingsActivity::class.java))
        }
    }

    // ------------------------------------------------------ layout choice

    private fun buildLayoutChoices() {
        val layouts = store.list()
        val active = store.activeId
        for (layout in layouts) {
            val button = RadioButton(this).apply {
                id = View.generateViewId()
                text = layout.name
                isChecked = layout.id == active
            }
            layoutIds[button.id] = layout.id
            binding.groupLayout.addView(button)
        }
        binding.groupLayout.setOnCheckedChangeListener { _, checkedId ->
            layoutIds[checkedId]?.let { store.activeId = it }
        }
    }

    // ------------------------------------------------------------ sliders

    private fun bindSliders() {
        slider(
            bar = binding.seekStickRadius,
            label = binding.labelStickRadius,
            titleRes = R.string.setting_stick_radius,
            min = 0.08f, max = 0.30f,
            get = { prefs.stickRadius },
            set = { prefs.stickRadius = it },
            format = { "${(it / Prefs.DEFAULT_STICK_RADIUS * 100).toInt()}%" },
        )
        slider(
            bar = binding.seekDeadzone,
            label = binding.labelDeadzone,
            titleRes = R.string.setting_deadzone,
            min = 0f, max = 0.40f,
            get = { prefs.deadzone },
            set = { prefs.deadzone = it },
            format = { "${(it * 100).toInt()}%" },
        )
        slider(
            bar = binding.seekCurve,
            label = binding.labelCurve,
            titleRes = R.string.setting_curve,
            min = 1f, max = 3f,
            get = { prefs.curve },
            set = { prefs.curve = it },
            format = { if (it < 1.05f) "off" else "%.1fx".format(it) },
        )
        slider(
            bar = binding.seekOpacity,
            label = binding.labelOpacity,
            titleRes = R.string.setting_opacity,
            min = 0.15f, max = 1f,
            get = { prefs.opacity },
            set = { prefs.opacity = it },
            format = { "${(it * 100).toInt()}%" },
        )
        slider(
            bar = binding.seekSizeScale,
            label = binding.labelSizeScale,
            titleRes = R.string.setting_size_scale,
            min = 0.6f, max = 1.6f,
            get = { prefs.sizeScale },
            set = { prefs.sizeScale = it },
            format = { "${(it * 100).toInt()}%" },
        )
    }

    // Not inline: Kotlin forbids local functions inside inline functions, and this
    // runs five times at screen setup, so there is nothing to gain.
    private fun slider(
        bar: SeekBar,
        label: TextView,
        titleRes: Int,
        min: Float,
        max: Float,
        get: () -> Float,
        set: (Float) -> Unit,
        format: (Float) -> String,
    ) {
        val title = getString(titleRes)
        fun show(v: Float) {
            label.text = "$title  —  ${format(v)}"
        }

        val current = get()
        bar.progress = (((current - min) / (max - min)) * 100f).toInt().coerceIn(0, 100)
        show(current)

        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = min + (max - min) * (progress / 100f)
                set(value)
                // Read back, because Prefs clamps to its own valid range.
                show(get())
            }

            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })
    }

    // ----------------------------------------------------------- switches

    private fun bindSwitches() {
        binding.switchHaptics.isChecked = prefs.haptics
        binding.switchHaptics.setOnCheckedChangeListener { _, on -> prefs.haptics = on }

        binding.switchDigitalTriggers.isChecked = prefs.digitalTriggers
        binding.switchDigitalTriggers.setOnCheckedChangeListener { _, on ->
            prefs.digitalTriggers = on
        }

        binding.switchGameRumble.isChecked = prefs.gameRumble
        binding.switchGameRumble.setOnCheckedChangeListener { _, on -> prefs.gameRumble = on }
    }

    // -------------------------------------------------------- diagnostics

    /**
     * Shown so a user who hits trouble has something concrete to report, and so
     * the HID profile question can be answered without a terminal.
     */
    private fun showDiagnostics() {
        val text = when (val cap = HidCapability.check(this)) {
            is HidCapability.Result.Ready -> buildString {
                appendLine("${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                append("Bluetooth HID Device: available")
            }

            is HidCapability.Result.Failed -> cap.diagnostic
        }
        binding.textDiagnostics.text = text
    }
}
