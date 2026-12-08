package com.controleremulator.ui

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.controleremulator.R
import com.controleremulator.layout.LayoutStore
import com.controleremulator.layout.PadLayout

/**
 * The one-tap layout list shared by the Connect screen, the pad's long-press handle and the
 * editor's "Switch to…". It only reports the choice: what to do with it differs per screen.
 */
internal object LayoutPicker {

    fun show(context: Context, store: LayoutStore, currentId: String?, onPicked: (PadLayout) -> Unit) {
        val layouts = store.list()
        val checked = layouts.indexOfFirst { it.id == currentId }
        AlertDialog.Builder(context)
            .setTitle(R.string.layouts_pick_title)
            .setSingleChoiceItems(layouts.map { it.name }.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                onPicked(layouts[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
