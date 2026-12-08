package com.controleremulator.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import com.controleremulator.R
import com.controleremulator.hid.ControllerType

/** Shared by the Connect and Settings screens so both switch controller type the same way. */
object ControllerTypeUi {

    @StringRes
    fun nameRes(type: ControllerType): Int = when (type) {
        ControllerType.XBOX_BLE -> R.string.controller_type_xbox
        ControllerType.CLASSIC -> R.string.controller_type_generic
    }

    fun other(type: ControllerType): ControllerType = when (type) {
        ControllerType.XBOX_BLE -> ControllerType.CLASSIC
        ControllerType.CLASSIC -> ControllerType.XBOX_BLE
    }

    /**
     * Asks before switching: the host has to pair the phone again, and a user who
     * taps this by accident would otherwise lose a working pairing without knowing why.
     */
    fun confirmSwitch(context: Context, target: ControllerType, onConfirm: () -> Unit, onCancel: () -> Unit = {}) {
        AlertDialog.Builder(context)
            .setTitle(R.string.controller_switch_title)
            .setMessage(context.getString(R.string.controller_switch_body, context.getString(nameRes(target))))
            .setPositiveButton(R.string.controller_switch_confirm) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.action_cancel) { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .show()
    }
}
