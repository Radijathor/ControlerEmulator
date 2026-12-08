package com.controleremulator.ui

import android.graphics.Typeface
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.controleremulator.R
import com.controleremulator.hid.HidKeys
import com.controleremulator.keymap.InputSection
import com.controleremulator.keymap.KeyMap
import com.controleremulator.keymap.PadInput

/**
 * Edits which key each pad input sends in keyboard mode. Saves on every
 * choice; there is no separate apply step. No transport here: the Connect and
 * Pad screens apply prefs when they resume.
 */
class KeyBindingsActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout
    private val rows = mutableMapOf<PadInput, Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val pad = dp(24)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        setContentView(ScrollView(this).apply { addView(list) })
        build()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, MENU_RESET, Menu.NONE, R.string.key_bindings_reset)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != MENU_RESET) return super.onOptionsItemSelected(item)
        AlertDialog.Builder(this)
            .setMessage(R.string.key_bindings_reset_confirm)
            .setPositiveButton(R.string.action_reset) { _, _ ->
                prefs.keyMap = KeyMap.DEFAULT
                refresh()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
        return true
    }

    private fun build() {
        var section: InputSection? = null
        for (input in PadInput.entries) {
            if (input.section != section) {
                section = input.section
                list.addView(TextView(this).apply {
                    text = input.section.label
                    textSize = 16f
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(0, dp(20), 0, dp(4))
                })
            }
            val row = Button(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4) }
                setOnClickListener { pickGroup(input) }
            }
            rows[input] = row
            list.addView(row)
        }
        refresh()
    }

    private fun refresh() {
        val map = prefs.keyMap
        for ((input, button) in rows) {
            button.text = "${input.label}:  ${HidKeys.label(map.usageFor(input))}"
        }
    }

    private fun pickGroup(input: PadInput) {
        val groups = HidKeys.Group.entries
        val items = (listOf(getString(R.string.key_bindings_none)) + groups.map { it.label }).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("${input.section.label}: ${input.label}")
            .setItems(items) { _, which ->
                if (which == 0) save(input, HidKeys.NONE) else pickKey(input, groups[which - 1])
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun pickKey(input: PadInput, group: HidKeys.Group) {
        val keys = HidKeys.inGroup(group)
        AlertDialog.Builder(this)
            .setTitle(group.label)
            .setItems(keys.map { it.label }.toTypedArray()) { _, which -> save(input, keys[which].usage) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun save(input: PadInput, usage: Int) {
        prefs.keyMap = prefs.keyMap.with(input, usage)
        refresh()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val MENU_RESET = 1
    }
}
