package com.controleremulator.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.controleremulator.R
import com.controleremulator.databinding.ActivityConnectBinding
import com.controleremulator.hid.ControllerType
import com.controleremulator.hid.HidCapability
import com.controleremulator.hid.HidDescriptor
import com.controleremulator.hid.HidService
import com.controleremulator.hid.HidTransport
import com.controleremulator.hid.OutputMode
import com.controleremulator.hid.PadConnectionState

/**
 * The front door: permissions, the preflight check, pairing, and the way into
 * the pad.
 *
 * This screen carries the design's "never fail silently" rule. A phone without
 * the Bluetooth HID Device profile gets a dedicated terminal explanation instead
 * of a pad that does nothing, because the latter looks like a bug in the app
 * when it is a limitation of the hardware.
 */
class ConnectActivity : AppCompatActivity(), HidTransport.Listener {

    private lateinit var binding: ActivityConnectBinding

    private var transport: HidTransport? = null
    private var binder: HidService.LocalBinder? = null
    private var bound = false
    private lateinit var prefs: Prefs
    private var repairDialogShowing = false

    /**
     * True once the user has been through the permission prompt in this
     * session, so a denial does not re-prompt in a loop on every resume.
     */
    private var permissionsRequested = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val b = service as? HidService.LocalBinder ?: return
            binder = b
            // Settings may have changed the type while the service stayed alive; a no-op when it already matches.
            b.switchTo(prefs.controllerType)
            transport = b.transport.also {
                it.addListener(this@ConnectActivity)
                // The service deliberately does not start the transport itself:
                // this screen owns the permission flow, so it decides when.
                it.start()
            }
            bound = true
            transport?.setOutput(prefs.outputMode, prefs.keyMap)
            checkRepairNotice()
            render()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            transport?.removeListener(this@ConnectActivity)
            transport = null
            binder = null
            bound = false
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            evaluate()
        }

    private val enableBluetoothLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            evaluate()
        }

    private val discoverableLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            render()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConnectBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = Prefs(this)
        renderControllerType()

        binding.btnControllerType.setOnClickListener { confirmControllerSwitch() }
        binding.btnOutputMode.setOnClickListener {
            prefs.outputMode =
                if (prefs.outputMode == OutputMode.GAMEPAD) OutputMode.KEYBOARD else OutputMode.GAMEPAD
            transport?.setOutput(prefs.outputMode, prefs.keyMap)
            renderOutputMode()
        }
        binding.btnDiscoverable.setOnClickListener { requestDiscoverable() }
        binding.btnDisconnect.setOnClickListener { transport?.disconnectHost() }
        binding.btnLayout.setOnClickListener { pickLayout() }
        binding.btnOpenPad.setOnClickListener {
            startActivity(Intent(this, PadActivity::class.java))
        }
        binding.btnEditLayout.setOnClickListener {
            startActivity(Intent(this, EditorActivity::class.java))
        }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnCopyDiagnostic.setOnClickListener { copyDiagnostic() }
    }

    override fun onStart() {
        super.onStart()
        evaluate()
    }

    override fun onResume() {
        super.onResume()
        // Re-check on return from system Bluetooth settings or a permission dialog.
        evaluate()
        // A device paired while the app was in the background should appear without a restart.
        refreshPairedHosts(transport?.connectionState == PadConnectionState.CONNECTED)
        // Settings and the bindings screen change prefs without a transport.
        transport?.setOutput(prefs.outputMode, prefs.keyMap)
        renderOutputMode()
        renderLayoutName()
        checkRepairNotice()
    }

    override fun onStop() {
        super.onStop()
        if (bound) {
            transport?.removeListener(this)
            unbindService(connection)
            bound = false
        }
    }

    // ---------------------------------------------------------------- preflight

    /**
     * Decides which of the three faces this screen wears: working, blocked, or
     * terminally unsupported.
     */
    private fun evaluate() {
        when (val result = HidCapability.check(this)) {
            is HidCapability.Result.Ready -> {
                showGroup(main = true)
                ensureService()
                render()
            }

            is HidCapability.Result.Unsupported -> showUnsupported(result)

            is HidCapability.Result.Blocked -> {
                if (result.reason == HidCapability.Reason.PERMISSIONS_MISSING &&
                    !permissionsRequested
                ) {
                    permissionsRequested = true
                    requestPermissions()
                } else {
                    showBlocked(result)
                }
            }
        }
    }

    private fun requestPermissions() {
        val wanted = HidCapability.requiredPermissions().toMutableList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !HidService.notificationsAllowed(this)
        ) {
            // Only affects whether the ongoing notification can be shown. A
            // denial is not fatal, so it rides along rather than gating anything.
            wanted += Manifest.permission.POST_NOTIFICATIONS
        }
        permissionLauncher.launch(wanted.toTypedArray())
    }

    private fun ensureService() {
        HidService.start(this)
        if (!bound) {
            bindService(Intent(this, HidService::class.java), connection, Context.BIND_AUTO_CREATE)
        }
    }

    // ------------------------------------------------------------------ rendering

    private fun showGroup(
        main: Boolean = false,
        blocked: Boolean = false,
        unsupported: Boolean = false,
    ) {
        binding.groupMain.visibility = if (main) android.view.View.VISIBLE else android.view.View.GONE
        binding.groupBlocked.visibility = if (blocked) android.view.View.VISIBLE else android.view.View.GONE
        binding.groupUnsupported.visibility =
            if (unsupported) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun showBlocked(failed: HidCapability.Result.Failed) {
        showGroup(blocked = true)
        when (failed.reason) {
            HidCapability.Reason.BLUETOOTH_OFF -> {
                binding.textBlockedTitle.setText(R.string.bluetooth_off)
                binding.textBlockedBody.text = failed.userMessage
                binding.btnBlockedAction.setText(R.string.bluetooth_turn_on)
                binding.btnBlockedAction.setOnClickListener {
                    enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                }
            }

            else -> {
                binding.textBlockedTitle.setText(R.string.permission_title)
                binding.textBlockedBody.text = failed.userMessage
                binding.btnBlockedAction.setText(R.string.permission_grant)
                binding.btnBlockedAction.setOnClickListener { requestPermissions() }
            }
        }
    }

    private fun showUnsupported(failed: HidCapability.Result.Failed) {
        showGroup(unsupported = true)
        // The static body explains the classic HID Device profile; LE failures carry their own wording.
        if (prefs.controllerType == ControllerType.XBOX_BLE) {
            binding.textUnsupportedBody.text = failed.userMessage
        } else {
            binding.textUnsupportedBody.setText(R.string.unsupported_body)
        }
        binding.textDiagnostic.text = failed.diagnostic
    }

    private fun renderLayoutName() {
        // loadActive also covers a missing or unreadable active layout, so the label names what the pad will load.
        val (_, layout) = LayoutAccess.loadActive(this)
        binding.btnLayout.text = getString(R.string.connect_layout_button, layout.name)
    }

    private fun pickLayout() {
        val (store, layout) = LayoutAccess.loadActive(this)
        LayoutPicker.show(this, store, layout.id) { picked ->
            store.activeId = picked.id
            renderLayoutName()
        }
    }

    private fun renderOutputMode() {
        // Xbox mode has no keyboard output, so there is nothing to toggle.
        val keyboardAvailable = transport?.supportsKeyboard ?: (prefs.controllerType == ControllerType.CLASSIC)
        binding.btnOutputMode.visibility = if (keyboardAvailable) android.view.View.VISIBLE else android.view.View.GONE
        if (!keyboardAvailable) return
        if (prefs.outputMode == OutputMode.GAMEPAD && transport?.bridgeActive == true) {
            binding.btnOutputMode.setText(R.string.output_mode_button_bridge)
            return
        }
        val name = getString(
            if (prefs.outputMode == OutputMode.KEYBOARD) R.string.output_mode_keyboard else R.string.output_mode_gamepad,
        )
        binding.btnOutputMode.text = getString(R.string.output_mode_button, name)
    }

    /**
     * Hosts cache the descriptor from when they paired, so one that paired
     * against an older descriptor never sees a newer collection (keyboard,
     * PC bridge) until it is re-paired. Only a phone that has connected before can have such a host.
     */
    private fun checkRepairNotice() {
        val t = transport ?: return
        // The descriptor version is the classic HID descriptor; the LE identity never changes with it.
        if (t.controllerType != ControllerType.CLASSIC) return
        if (prefs.notifiedDescriptorVersion >= HidDescriptor.VERSION || repairDialogShowing) return
        if (t.lastHostAddress == null) {
            prefs.notifiedDescriptorVersion = HidDescriptor.VERSION
            return
        }
        repairDialogShowing = true
        AlertDialog.Builder(this)
            .setTitle(R.string.repair_title)
            .setMessage(R.string.repair_body)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener {
                prefs.notifiedDescriptorVersion = HidDescriptor.VERSION
                repairDialogShowing = false
            }
            .show()
    }

    private fun render() {
        val t = transport ?: return
        renderControllerType()
        renderOutputMode()

        // The transport can only discover some failures by trying, so a terminal
        // one surfaces here rather than in the preflight above.
        t.lastFailure?.let {
            if (it is HidCapability.Result.Unsupported) {
                showUnsupported(it)
                return
            }
        }

        val state = t.connectionState
        val host = t.connectedHostName
        val xbox = t.controllerType == ControllerType.XBOX_BLE

        binding.textState.text = when (state) {
            PadConnectionState.IDLE -> getString(R.string.state_idle)
            PadConnectionState.REGISTERING -> getString(R.string.state_registering)
            PadConnectionState.WAITING_FOR_HOST ->
                getString(if (xbox) R.string.state_waiting_xbox else R.string.state_waiting)
            PadConnectionState.CONNECTING -> getString(R.string.state_connecting)
            PadConnectionState.CONNECTED ->
                getString(if (xbox) R.string.state_connected_xbox else R.string.state_connected, host ?: "?")
            PadConnectionState.DISCONNECTED -> getString(R.string.state_disconnected)
            PadConnectionState.BLOCKED -> getString(R.string.state_blocked)
            PadConnectionState.UNSUPPORTED, PadConnectionState.ERROR ->
                getString(R.string.state_error)
        }

        t.lastError.let { detail ->
            binding.textStateDetail.visibility =
                if (detail.isNullOrBlank()) android.view.View.GONE else android.view.View.VISIBLE
            binding.textStateDetail.text = detail ?: ""
        }

        val connected = state == PadConnectionState.CONNECTED
        binding.btnDisconnect.visibility =
            if (connected) android.view.View.VISIBLE else android.view.View.GONE
        // Discoverable is a classic-Bluetooth concept; an LE phone just advertises.
        binding.btnDiscoverable.visibility =
            if (connected || xbox) android.view.View.GONE else android.view.View.VISIBLE

        // Pairing has to be started from the other device, so name this phone as
        // it will actually appear over there.
        binding.textPairInstructions.text =
            if (connected) ""
            else getString(if (xbox) R.string.xbox_pair_instructions else R.string.pair_instructions, localBluetoothName())
        binding.textPairInstructions.visibility =
            if (connected) android.view.View.GONE else android.view.View.VISIBLE

        refreshPairedHosts(connected)
    }

    /**
     * The phone can start the link itself to a device it is already paired
     * with, so first use does not depend on the host initiating.
     */
    private fun refreshPairedHosts(connected: Boolean) {
        val t = transport
        val mainShowing = binding.groupMain.visibility == android.view.View.VISIBLE
        if (connected || t == null || !mainShowing || !t.canInitiateConnection) {
            binding.textPairedTitle.visibility = android.view.View.GONE
            binding.listPairedHosts.visibility = android.view.View.GONE
            binding.textPairedEmpty.visibility = android.view.View.GONE
            return
        }

        val hosts = t.pairedHosts()
        binding.listPairedHosts.removeAllViews()
        val marginPx = (8 * resources.displayMetrics.density).toInt()
        for (host in hosts) {
            val button = Button(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = marginPx }
                text = if (host.isLastUsed) getString(R.string.paired_host_last, host.name) else host.name
                setOnClickListener { t.connectTo(host.address) }
            }
            binding.listPairedHosts.addView(button)
        }

        val empty = hosts.isEmpty()
        binding.textPairedTitle.visibility = android.view.View.VISIBLE
        binding.textPairedEmpty.visibility = if (empty) android.view.View.VISIBLE else android.view.View.GONE
        binding.listPairedHosts.visibility = if (empty) android.view.View.GONE else android.view.View.VISIBLE
    }

    // ------------------------------------------------------- controller type

    private fun renderControllerType() {
        val name = getString(ControllerTypeUi.nameRes(prefs.controllerType))
        binding.btnControllerType.text = getString(R.string.controller_type_button, name)
    }

    private fun confirmControllerSwitch() {
        val target = ControllerTypeUi.other(prefs.controllerType)
        ControllerTypeUi.confirmSwitch(this, target, onConfirm = { switchController(target) })
    }

    private fun switchController(target: ControllerType) {
        prefs.controllerType = target
        val b = binder
        if (b == null) { // not bound yet: the pref is read when the service connects
            renderControllerType()
            return
        }
        transport?.removeListener(this)
        b.switchTo(target)
        transport = b.transport.also {
            it.addListener(this)
            it.start()
            it.setOutput(prefs.outputMode, prefs.keyMap)
        }
        // evaluate() rather than render(): the old type may have left the unsupported or blocked face up.
        evaluate()
    }

    // -------------------------------------------------------------------- helpers

    /** Reading the adapter name needs BLUETOOTH_CONNECT on API 31+. */
    private fun localBluetoothName(): String =
        try {
            HidCapability.adapterOrNull(this)?.name ?: getString(R.string.app_name)
        } catch (e: SecurityException) {
            getString(R.string.app_name)
        }

    private fun requestDiscoverable() {
        try {
            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
            }
            discoverableLauncher.launch(intent)
        } catch (e: SecurityException) {
            Toast.makeText(this, R.string.permission_title, Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyDiagnostic() {
        val text = binding.textDiagnostic.text?.toString().orEmpty()
        if (text.isBlank()) return
        val cm = getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
        Toast.makeText(this, R.string.diagnostic_copied, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------- transport listener

    override fun onConnectionStateChanged(state: PadConnectionState, detail: String?) {
        // The transport posts to the main thread already, but guard anyway: this
        // callback is part of a public interface and a future transport might not.
        runOnUiThread {
            if (state == PadConnectionState.UNSUPPORTED) {
                transport?.lastFailure?.let { showUnsupported(it); return@runOnUiThread }
            }
            render()
        }
    }

    override fun onBridgeChanged(active: Boolean) {
        runOnUiThread { renderOutputMode() }
    }

    private companion object {
        /** Long enough to find the phone on the other device without hunting. */
        const val DISCOVERABLE_SECONDS = 300
    }
}
