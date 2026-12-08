package com.controleremulator.hid

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.content.SharedPreferences
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.controleremulator.keymap.KeyMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

/**
 * [HidTransport] that presents the phone as a Bluetooth LE Xbox Wireless
 * Controller (HID over GATT), so Windows binds its built-in xinputhid driver.
 * The identity and report formats are [XboxBle], proven by the 2026-11-30 spike.
 *
 * Threading mirrors [BluetoothHidTransport]:
 *  - [submit] (UI thread) copies into a one-slot mailbox under [lock] and returns.
 *  - One sender thread owns every notification. It ticks at 100 Hz, wakes early on
 *    a digital edge, skips unchanged reports, and re-sends every 20 ms while the
 *    keep-alive is on.
 *  - GATT callbacks arrive on Binder threads; listeners are notified on the main thread.
 *
 * LE rule: at most one notification in flight. The sender waits for
 * onNotificationSent (bounded, so a lost callback cannot wedge it) before the
 * next one, and by then it picks up the newest mailbox state. Notifying faster
 * makes the stack report busy and the report is dropped.
 */
@SuppressLint("MissingPermission") // SecurityException is caught around every call via guarded().
class BleXboxTransport(context: Context) : HidTransport {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<HidTransport.Listener>()

    // ---- observable state ------------------------------------------------------
    @Volatile private var state: PadConnectionState = PadConnectionState.IDLE
    @Volatile private var hostName: String? = null
    @Volatile private var error: String? = null

    @Volatile override var lastFailure: HidCapability.Result.Failed? = null
        private set

    override val controllerType: ControllerType get() = ControllerType.XBOX_BLE
    override val supportsKeyboard: Boolean get() = false
    override val supportsTyping: Boolean get() = true
    override val canInitiateConnection: Boolean get() = false
    override val connectionState: PadConnectionState get() = state
    override val connectedHostName: String? get() = hostName
    override val lastError: String? get() = error
    override val lastHostName: String? get() = prefs.getString(KEY_LAST_NAME, null)
    override val lastHostAddress: String? get() = prefs.getString(KEY_LAST_ADDRESS, null)

    // Always gamepad: Xbox mode types text through its keyboard report (typeKeys) but has no
    // sticks-as-keys mode. The keyboard collection itself was verified on hardware to
    // coexist with xinputhid (2026-11-30).
    override val outputMode: OutputMode get() = OutputMode.GAMEPAD
    override val bridgeActive: Boolean get() = false

    // ---- GATT objects ------------------------------------------------------------
    @Volatile private var started = false
    @Volatile private var servicesReady = false
    @Volatile private var server: BluetoothGattServer? = null
    @Volatile private var advertising = false
    private val pendingServices = ArrayDeque<BluetoothGattService>()

    @Volatile private var inputReport: BluetoothGattCharacteristic? = null
    @Volatile private var keyboardReport: BluetoothGattCharacteristic? = null
    @Volatile private var outputReport: BluetoothGattCharacteristic? = null
    @Volatile private var batteryLevel: BluetoothGattCharacteristic? = null

    /** Plain-read values by characteristic UUID. The two Report characteristics share a UUID and are matched by identity instead. */
    private val staticValues = HashMap<java.util.UUID, ByteArray>()

    @Volatile private var connectedDevice: BluetoothDevice? = null
    @Volatile private var inputSubscribed = false
    @Volatile private var keyboardSubscribed = false
    @Volatile private var batterySubscribed = false
    @Volatile private var lastBattery = -1

    // ---- mailbox + sender thread -----------------------------------------------------
    private val lock = Object()
    private val mailbox = PadState()      // guarded by lock
    private var edgePending = false       // guarded by lock: digital change, send now
    private var forceSend = false         // guarded by lock: send even if bytes are unchanged
    private var batteryToSend = -1        // guarded by lock: level waiting for the sender to notify
    // Typed events (usage, TYPED_SHIFT when LeftShift is held), oldest first.
    private val typedQueue = java.util.ArrayDeque<Int>() // guarded by lock
    private var typedOverflowLogged = false              // guarded by lock
    private val keyboardState = ByteArray(XboxBle.KEYBOARD_REPORT_SIZE) // guarded by lock: what a read of the keyboard report returns
    private var senderThread: Thread? = null
    @Volatile private var senderRunning = false
    @Volatile private var keepAlive = false

    /** One-in-flight pacing: set before a notify, cleared by onNotificationSent. */
    private val ackLock = Object()
    private var ackPending = false        // guarded by ackLock

    // ---- rumble ----------------------------------------------------------------------
    @Volatile private var rumbleEnabled = true
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    // ---- Public API ------------------------------------------------------------------------

    /** Kept out of the transport's constructor so it stays free of UI prefs; the service applies [Prefs.gameRumble]. */
    fun setRumbleEnabled(enabled: Boolean) {
        rumbleEnabled = enabled
        if (!enabled) cancelVibration()
    }

    override fun start() {
        if (started) return
        if (state == PadConnectionState.UNSUPPORTED) {
            publish(PadConnectionState.UNSUPPORTED, error)
            return
        }
        val pre = HidCapability.checkLe(appContext)
        if (pre is HidCapability.Result.Failed) {
            fail(pre)
            return
        }

        started = true
        servicesReady = false
        error = null
        lastFailure = null
        publish(PadConnectionState.REGISTERING, null)

        val manager = appContext.getSystemService(BluetoothManager::class.java)
        var opened: BluetoothGattServer? = null
        val ran = guarded { opened = manager?.openGattServer(appContext, gattCallback); true }
        if (ran == null) return // SecurityException, already published as BLOCKED
        val srv = opened
        if (srv == null) {
            started = false
            fail(HidCapability.failure(appContext, HidCapability.Reason.GATT_SERVER_UNAVAILABLE, "openGattServer returned null"))
            return
        }
        server = srv

        // Android takes one addService at a time, each confirmed by onServiceAdded.
        staticValues.clear()
        pendingServices.clear()
        pendingServices.add(buildDeviceInfo())
        pendingServices.add(buildBattery())
        pendingServices.add(buildHid())
        addNextService()
        startSender()
    }

    override fun stop() {
        stopSender()
        mainHandler.removeCallbacks(batteryTick)
        stopAdvertising()
        val srv = server
        server = null
        guarded { srv?.close() }
        pendingServices.clear()
        inputReport = null
        keyboardReport = null
        outputReport = null
        batteryLevel = null
        connectedDevice = null
        inputSubscribed = false
        keyboardSubscribed = false
        batterySubscribed = false
        servicesReady = false
        started = false
        hostName = null
        cancelVibration()
        resetMailbox()
        if (state != PadConnectionState.UNSUPPORTED) publish(PadConnectionState.IDLE, null)
    }

    override fun submit(state: PadState) {
        synchronized(lock) {
            if (mailbox.digitalDiffers(state)) {
                edgePending = true
                mailbox.copyFrom(state)
                lock.notify()
            } else {
                mailbox.copyFrom(state)
            }
        }
    }

    override fun setKeepAlive(enabled: Boolean) {
        keepAlive = enabled
    }

    override fun typeKeys(strokes: List<KeyStroke>) {
        if (strokes.isEmpty()) return
        synchronized(lock) {
            // Queued text would otherwise replay into whatever host connects next.
            if (connectedDevice == null) return
            for (s in strokes) enqueueTypedLocked(s.usage or (if (s.shift) TYPED_SHIFT else 0))
            edgePending = true
            lock.notify()
        }
    }

    override fun pressBackspace(count: Int) {
        if (count <= 0) return
        synchronized(lock) {
            if (connectedDevice == null) return
            repeat(count) { enqueueTypedLocked(HidKeys.BACKSPACE) }
            edgePending = true
            lock.notify()
        }
    }

    /** Caller holds [lock]. Drops the excess past [TYPED_QUEUE_MAX] rather than growing without bound. */
    private fun enqueueTypedLocked(event: Int) {
        if (typedQueue.size >= TYPED_QUEUE_MAX) {
            if (!typedOverflowLogged) {
                typedOverflowLogged = true
                Log.w(TAG, "typed-key queue full ($TYPED_QUEUE_MAX); dropping keystrokes")
            }
            return
        }
        typedQueue.addLast(event)
    }

    /** The key map is irrelevant here and KEYBOARD is ignored: Xbox mode has no sticks-as-keys mode, only typed text. */
    override fun setOutput(mode: OutputMode, keyMap: KeyMap) {
        this.keyMap = keyMap
    }

    @Volatile private var keyMap: KeyMap = KeyMap.DEFAULT

    /** The phone is the LE peripheral: it cannot dial a host, only be findable. */
    override fun reconnectLastHost() = ensureAdvertising()

    override fun connectTo(address: String) = ensureAdvertising()

    override fun pairedHosts(): List<PairedHost> = emptyList()

    override fun disconnectHost() {
        val dev = connectedDevice ?: return
        resetMailbox()
        guarded { server?.cancelConnection(dev) }
    }

    override fun addListener(listener: HidTransport.Listener) {
        listeners.addIfAbsent(listener)
    }

    override fun removeListener(listener: HidTransport.Listener) {
        listeners.remove(listener)
    }

    // ---- Services ------------------------------------------------------------------------------

    private fun addNextService() {
        val next = pendingServices.firstOrNull()
        val srv = server
        if (srv == null) return
        if (next == null) {
            servicesReady = true
            publish(PadConnectionState.WAITING_FOR_HOST, null)
            startAdvertising()
            return
        }
        val accepted = guarded { srv.addService(next) }
        if (accepted == false) rejectService(next)
    }

    private fun rejectService(service: BluetoothGattService) {
        started = false
        fail(HidCapability.failure(appContext, HidCapability.Reason.GATT_SERVICE_REJECTED, "service ${service.uuid}"))
    }

    private fun buildDeviceInfo(): BluetoothGattService {
        val s = BluetoothGattService(XboxBle.DEVICE_INFORMATION_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        s.addCharacteristic(readOnly(XboxBle.PNP_ID_CHAR, XboxBle.PNP_ID, encrypted = false))
        s.addCharacteristic(readOnly(XboxBle.MANUFACTURER_NAME_CHAR, XboxBle.MANUFACTURER_NAME.toByteArray(), encrypted = false))
        return s
    }

    private fun buildBattery(): BluetoothGattService {
        val s = BluetoothGattService(XboxBle.BATTERY_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val level = BluetoothGattCharacteristic(
            XboxBle.BATTERY_LEVEL_CHAR,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        level.addDescriptor(cccd())
        s.addCharacteristic(level)
        batteryLevel = level
        return s
    }

    private fun buildHid(): BluetoothGattService {
        val s = BluetoothGattService(XboxBle.HID_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)

        s.addCharacteristic(readOnly(XboxBle.HID_INFORMATION_CHAR, XboxBle.HID_INFORMATION, encrypted = true))
        s.addCharacteristic(readOnly(XboxBle.REPORT_MAP_CHAR, XboxBle.REPORT_MAP, encrypted = true))

        s.addCharacteristic(
            BluetoothGattCharacteristic(
                XboxBle.HID_CONTROL_POINT_CHAR,
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED,
            ),
        )

        s.addCharacteristic(
            BluetoothGattCharacteristic(
                XboxBle.PROTOCOL_MODE_CHAR,
                BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED,
            ),
        )
        staticValues[XboxBle.PROTOCOL_MODE_CHAR] = byteArrayOf(0x01) // report protocol

        val input = BluetoothGattCharacteristic(
            XboxBle.REPORT_CHAR,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED,
        )
        input.addDescriptor(reportReference(XboxBle.INPUT_REPORT_ID, XboxBle.REPORT_TYPE_INPUT))
        input.addDescriptor(cccd())
        s.addCharacteristic(input)
        inputReport = input

        val output = BluetoothGattCharacteristic(
            XboxBle.REPORT_CHAR,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED,
        )
        output.addDescriptor(reportReference(XboxBle.OUTPUT_REPORT_ID, XboxBle.REPORT_TYPE_OUTPUT))
        s.addCharacteristic(output)
        outputReport = output

        // Last, so the gamepad characteristics keep the handles the spike proved.
        val keyboard = BluetoothGattCharacteristic(
            XboxBle.REPORT_CHAR,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED,
        )
        keyboard.addDescriptor(reportReference(XboxBle.KEYBOARD_REPORT_ID, XboxBle.REPORT_TYPE_INPUT))
        keyboard.addDescriptor(cccd())
        s.addCharacteristic(keyboard)
        keyboardReport = keyboard
        return s
    }

    private fun readOnly(uuid: java.util.UUID, value: ByteArray, encrypted: Boolean): BluetoothGattCharacteristic {
        staticValues[uuid] = value
        return BluetoothGattCharacteristic(
            uuid,
            BluetoothGattCharacteristic.PROPERTY_READ,
            if (encrypted) BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED else BluetoothGattCharacteristic.PERMISSION_READ,
        )
    }

    private fun cccd() = BluetoothGattDescriptor(
        XboxBle.CCCD,
        BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
    )

    @Suppress("DEPRECATION") // setValue is the only way below API 33; reads are answered from the callback anyway.
    private fun reportReference(id: Int, type: Int) = BluetoothGattDescriptor(
        XboxBle.REPORT_REFERENCE,
        BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED,
    ).also { it.setValue(byteArrayOf(id.toByte(), type.toByte())) }

    // ---- Advertising ------------------------------------------------------------------------------

    private fun ensureAdvertising() {
        if (!started) start() else startAdvertising()
    }

    private fun startAdvertising() {
        if (!started || !servicesReady || advertising || connectedDevice != null) return
        val advertiser = guarded { HidCapability.adapterOrNull(appContext)?.bluetoothLeAdvertiser } ?: return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        // The name goes in the scan response: the HID UUID plus a long name would not fit one packet.
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(XboxBle.HID_SERVICE))
            .setIncludeDeviceName(false)
            .build()
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()
        advertising = true
        if (guarded { advertiser.startAdvertising(settings, data, scanResponse, advCallback); true } == null) {
            advertising = false
        }
    }

    private fun stopAdvertising() {
        if (!advertising) return
        advertising = false
        guarded { HidCapability.adapterOrNull(appContext)?.bluetoothLeAdvertiser?.stopAdvertising(advCallback) }
    }

    private val advCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            Log.i(TAG, "advertising")
        }

        override fun onStartFailure(errorCode: Int) {
            Log.w(TAG, "advertising failed, error=$errorCode")
            if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) return
            advertising = false
            if (errorCode == ADVERTISE_FAILED_FEATURE_UNSUPPORTED) {
                started = false
                fail(HidCapability.failure(appContext, HidCapability.Reason.LE_ADVERTISING_UNSUPPORTED, "advertise error $errorCode"))
            } else {
                publish(PadConnectionState.ERROR, "Couldn't start Bluetooth advertising (error $errorCode). Turn Bluetooth off and on, then try again.")
            }
        }
    }

    // ---- GATT server callbacks (Binder threads) --------------------------------------------------------

    private val gattCallback = object : BluetoothGattServerCallback() {

        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            Log.i(TAG, "onServiceAdded ${service.uuid} status=$status")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                rejectService(service)
                return
            }
            pendingServices.removeFirstOrNull()
            addNextService()
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            Log.i(TAG, "connection ${device.address} state=$newState status=$status")
            val current = connectedDevice
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (current != null && current.address != device.address) {
                        // One host at a time.
                        guarded { server?.cancelConnection(device) }
                        return
                    }
                    connectedDevice = device
                    stopAdvertising()
                    hostName = guarded { device.name }
                    publish(PadConnectionState.CONNECTING, null)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (current != null && current.address == device.address) onHostGone()
                }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            synchronized(ackLock) {
                ackPending = false
                ackLock.notifyAll()
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic,
        ) {
            val value = when {
                characteristic === inputReport -> encodeCurrent()
                characteristic === keyboardReport -> synchronized(lock) { keyboardState.copyOf() }
                characteristic === outputReport -> ByteArray(XboxBle.OUTPUT_REPORT_SIZE)
                characteristic.uuid == XboxBle.BATTERY_LEVEL_CHAR -> byteArrayOf(readBattery().also { lastBattery = it }.toByte())
                else -> staticValues[characteristic.uuid] ?: ByteArray(0)
            }
            respond(device, requestId, offset, value)
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor,
        ) {
            val owner = descriptor.characteristic
            @Suppress("DEPRECATION")
            val value = when (descriptor.uuid) {
                XboxBle.CCCD -> {
                    val on = when {
                        owner === inputReport -> inputSubscribed
                        owner === keyboardReport -> keyboardSubscribed
                        owner === batteryLevel -> batterySubscribed
                        else -> false
                    }
                    byteArrayOf(if (on) 1 else 0, 0)
                }
                else -> descriptor.value ?: ByteArray(0)
            }
            respond(device, requestId, offset, value)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            if (descriptor.uuid == XboxBle.CCCD) {
                val on = value != null && value.isNotEmpty() && (value[0].toInt() and 1) != 0
                val owner = descriptor.characteristic
                if (owner === inputReport) onInputSubscription(device, on)
                else if (owner === keyboardReport) onKeyboardSubscription(device, on)
                else if (owner === batteryLevel) batterySubscribed = on
            }
            if (responseNeeded) {
                guarded { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null) }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            if (characteristic === outputReport && value != null) {
                // One line per rumble command: the only way to tell "the host never sent
                // it" from "the phone's settings muted it" when a game's rumble seems dead.
                Log.d(TAG, "rumble write " + value.joinToString(" ") { "%02x".format(it) })
                XboxRumble.parse(value)?.let { vibrate(it) }
            }
            // Control point and protocol mode are accepted and ignored: report protocol is all there is.
            if (responseNeeded) {
                guarded { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null) }
            }
        }
    }

    /** Read Blob: the report map (283 bytes) is longer than one ATT packet, so the host reads it in pieces. */
    private fun respond(device: BluetoothDevice, requestId: Int, offset: Int, value: ByteArray) {
        if (offset > value.size) {
            guarded { server?.sendResponse(device, requestId, GATT_INVALID_OFFSET, offset, null) }
            return
        }
        val chunk = if (offset == 0) value else value.copyOfRange(offset, value.size)
        guarded { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, chunk) }
    }

    private fun onInputSubscription(device: BluetoothDevice, on: Boolean) {
        val current = connectedDevice
        if (current == null) {
            connectedDevice = device // callbacks can race; the writer is the host
            stopAdvertising()
        } else if (current.address != device.address) return
        inputSubscribed = on
        if (on) {
            if (hostName == null) hostName = guarded { device.name }
            val name = hostName ?: device.address
            prefs.edit().putString(KEY_LAST_ADDRESS, device.address).putString(KEY_LAST_NAME, name).apply()
            synchronized(lock) {
                // Start the host from a known state, whatever it missed before subscribing.
                forceSend = true
                edgePending = true
                lock.notify()
            }
            mainHandler.removeCallbacks(batteryTick)
            mainHandler.postDelayed(batteryTick, BATTERY_PERIOD_MS)
            publish(PadConnectionState.CONNECTED, name)
        } else {
            publish(PadConnectionState.CONNECTING, null)
        }
    }

    private fun onKeyboardSubscription(device: BluetoothDevice, on: Boolean) {
        val current = connectedDevice
        if (current != null && current.address != device.address) return
        keyboardSubscribed = on
        if (!on) synchronized(lock) { clearTypedLocked() }
    }

    private fun onHostGone() {
        connectedDevice = null
        inputSubscribed = false
        keyboardSubscribed = false
        batterySubscribed = false
        hostName = null
        mainHandler.removeCallbacks(batteryTick)
        cancelVibration() // a rumble the host never got to stop would buzz until its duration ran out
        resetMailbox()
        if (started && servicesReady) {
            publish(PadConnectionState.WAITING_FOR_HOST, null)
            startAdvertising()
        }
    }

    private fun encodeCurrent(): ByteArray {
        val snapshot = PadState()
        synchronized(lock) { snapshot.copyFrom(mailbox) }
        val out = ByteArray(XboxBle.INPUT_REPORT_SIZE)
        XboxReportEncoder.encode(snapshot, out)
        return out
    }

    // ---- Battery ---------------------------------------------------------------------------------------------

    private fun readBattery(): Int {
        val level = appContext.getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: return 100
        return if (level in 0..100) level else 100 // Int.MIN_VALUE when the phone cannot say
    }

    private val batteryTick = object : Runnable {
        override fun run() {
            if (connectedDevice == null) return
            val level = readBattery()
            if (level != lastBattery && batterySubscribed) {
                lastBattery = level
                // Through the sender, so it cannot overlap an input notification in flight.
                synchronized(lock) {
                    batteryToSend = level
                    edgePending = true
                    lock.notify()
                }
            }
            mainHandler.postDelayed(this, BATTERY_PERIOD_MS)
        }
    }

    // ---- Rumble ----------------------------------------------------------------------------------------------------

    private fun vibrate(rumble: Rumble) {
        if (!rumbleEnabled) {
            Log.d(TAG, "rumble ignored: turned off in settings")
            return
        }
        val v = vibrator ?: run {
            Log.w(TAG, "rumble ignored: no vibrator")
            return
        }
        Log.d(TAG, "rumble amplitude=${rumble.amplitude} durationMs=${rumble.durationMs}")
        try {
            if (rumble.amplitude <= 0f) {
                v.cancel()
                return
            }
            val amplitude = if (v.hasAmplitudeControl()) {
                (1 + (rumble.amplitude * 254f).roundToInt()).coerceIn(1, 255)
            } else {
                VibrationEffect.DEFAULT_AMPLITUDE
            }
            v.vibrate(VibrationEffect.createOneShot(rumble.durationMs, amplitude))
        } catch (e: RuntimeException) {
            Log.w(TAG, "vibrate failed: ${e.message}")
        }
    }

    private fun cancelVibration() {
        try {
            vibrator?.cancel()
        } catch (e: RuntimeException) {
            Log.w(TAG, "vibrate cancel failed: ${e.message}")
        }
    }

    // ---- Sender thread ------------------------------------------------------------------------------------------------------

    private fun startSender() {
        if (senderRunning) return
        senderRunning = true
        senderThread = Thread({ senderLoop() }, "ble-xbox-sender").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    private fun stopSender() {
        senderRunning = false
        synchronized(lock) { lock.notifyAll() }
        synchronized(ackLock) { ackLock.notifyAll() }
        senderThread = null // daemon; no join so the UI thread never waits
    }

    private fun senderLoop() {
        val local = PadState()
        val bytes = ByteArray(XboxBle.INPUT_REPORT_SIZE)
        val lastSent = ByteArray(XboxBle.INPUT_REPORT_SIZE)
        val batteryBytes = ByteArray(1)
        val kbBytes = ByteArray(XboxBle.KEYBOARD_REPORT_SIZE)
        // True between a typed key press and its release, which goes out on the next tick.
        var typedPressed = false
        var haveLast = false
        var lastSendAt = 0L
        var nextTick = System.nanoTime() + TICK_NANOS

        while (senderRunning) {
            var forced = false
            var battery = -1
            var typedEvent = -1
            var typedRelease = false
            synchronized(lock) {
                while (senderRunning && !edgePending) {
                    val remaining = nextTick - System.nanoTime()
                    if (remaining <= 0) break
                    try {
                        lock.wait(remaining / 1_000_000L, (remaining % 1_000_000L).toInt())
                    } catch (e: InterruptedException) {
                        return
                    }
                }
                local.copyFrom(mailbox)
                edgePending = false
                forced = forceSend
                forceSend = false
                battery = batteryToSend
                batteryToSend = -1
                if (typedPressed) {
                    typedPressed = false
                    typedRelease = true
                } else if (keyboardSubscribed) {
                    typedEvent = typedQueue.pollFirst() ?: -1
                    if (typedQueue.isEmpty()) typedOverflowLogged = false
                }
            }
            val now = System.nanoTime()
            if (now >= nextTick) {
                nextTick += TICK_NANOS
                if (nextTick < now) nextTick = now + TICK_NANOS // fell behind: do not burst to catch up
            }

            val srv = server
            val host = connectedDevice
            val input = inputReport
            if (srv == null || host == null || input == null || !inputSubscribed) {
                haveLast = false // the next subscription must send even an all-rest report
                typedPressed = false
                continue
            }

            val level = batteryLevel
            if (battery >= 0 && batterySubscribed && level != null) {
                batteryBytes[0] = battery.toByte()
                sendNotification(srv, host, level, batteryBytes)
            }

            // Typed report first, through the same ack wait as every other notification; the gamepad
            // report below then goes out in this same tick, so typing delays it by one ack at most.
            val keyboard = keyboardReport
            if ((typedEvent >= 0 || typedRelease) && keyboardSubscribed && keyboard != null) {
                kbBytes.fill(0)
                if (typedEvent >= 0) {
                    if (typedEvent and TYPED_SHIFT != 0) kbBytes[0] = LEFT_SHIFT_BIT.toByte()
                    kbBytes[2] = (typedEvent and TYPED_USAGE_MASK).toByte()
                }
                synchronized(lock) { System.arraycopy(kbBytes, 0, keyboardState, 0, kbBytes.size) }
                // Even a refused press gets its release next tick, so a key can never stay held on the host.
                sendNotification(srv, host, keyboard, kbBytes)
                if (typedEvent >= 0) typedPressed = true
            }

            XboxReportEncoder.encode(local, bytes)
            val keepAliveDue = keepAlive && System.nanoTime() - lastSendAt >= KEEPALIVE_NANOS
            if (!forced && !keepAliveDue && haveLast && bytes.contentEquals(lastSent)) continue

            if (sendNotification(srv, host, input, bytes)) {
                System.arraycopy(bytes, 0, lastSent, 0, lastSent.size)
                haveLast = true
                lastSendAt = System.nanoTime()
            } else {
                haveLast = false // retry on the next tick instead of assuming it got through
            }
        }
    }

    /**
     * Sends one notification and returns once the stack has confirmed it (or
     * [ACK_TIMEOUT_MS] has passed), so the caller never has two in flight.
     * Returns whether the stack accepted it.
     */
    @Suppress("DEPRECATION") // setValue + 3-arg notify below API 33; the value is marshalled synchronously, so reusing [value] is safe.
    private fun sendNotification(
        srv: BluetoothGattServer, host: BluetoothDevice, characteristic: BluetoothGattCharacteristic, value: ByteArray,
    ): Boolean {
        synchronized(ackLock) { ackPending = true }
        val accepted = guarded {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                srv.notifyCharacteristicChanged(host, characteristic, false, value) == BluetoothStatusCodes.SUCCESS
            } else {
                characteristic.value = value
                srv.notifyCharacteristicChanged(host, characteristic, false)
            }
        } ?: false
        if (!accepted) {
            synchronized(ackLock) { ackPending = false }
            return false
        }
        val deadline = System.nanoTime() + ACK_TIMEOUT_MS * 1_000_000L
        synchronized(ackLock) {
            while (ackPending && senderRunning) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                try {
                    ackLock.wait(remaining / 1_000_000L, (remaining % 1_000_000L).toInt())
                } catch (e: InterruptedException) {
                    break
                }
            }
            ackPending = false
        }
        return true
    }

    private fun resetMailbox() {
        synchronized(lock) {
            clearTypedLocked()
            mailbox.reset()
            edgePending = true
            lock.notify()
        }
    }

    /** Caller holds [lock]. A key held when the host drops is moot: its release is only sent while subscribed. */
    private fun clearTypedLocked() {
        typedQueue.clear()
        typedOverflowLogged = false
    }

    // ---- Helpers ---------------------------------------------------------------------------------------------------------------

    /** Runs a Bluetooth call; a SecurityException becomes a BLOCKED state and null. */
    private inline fun <T> guarded(block: () -> T): T? =
        try {
            block()
        } catch (e: SecurityException) {
            Log.w(TAG, "Bluetooth permission missing", e)
            val f = HidCapability.Result.Blocked(
                HidCapability.Reason.PERMISSIONS_MISSING,
                "Bluetooth permission was denied or revoked.",
                HidCapability.diagnostic(appContext, HidCapability.Reason.PERMISSIONS_MISSING, "SecurityException: ${e.message}"),
            )
            started = false
            fail(f)
            null
        }

    private fun fail(f: HidCapability.Result.Failed) {
        lastFailure = f
        error = f.userMessage
        val target = if (f is HidCapability.Result.Unsupported) PadConnectionState.UNSUPPORTED else PadConnectionState.BLOCKED
        publish(target, f.userMessage)
    }

    private fun publish(newState: PadConnectionState, detail: String?) {
        state = newState
        if (newState != PadConnectionState.UNSUPPORTED && newState != PadConnectionState.BLOCKED &&
            newState != PadConnectionState.ERROR
        ) {
            error = null
        } else if (detail != null) {
            error = detail
        }
        val notify = Runnable { for (l in listeners) l.onConnectionStateChanged(newState, detail) }
        if (Looper.myLooper() == Looper.getMainLooper()) notify.run() else mainHandler.post(notify)
    }

    companion object {
        private const val TAG = "BleXboxTransport"
        private const val PREFS_NAME = "ble_xbox_transport"
        private const val KEY_LAST_ADDRESS = "last_host_address"
        private const val KEY_LAST_NAME = "last_host_name"

        private const val TICK_NANOS = 10_000_000L // 100 Hz
        private const val KEEPALIVE_NANOS = 20_000_000L // same reasoning as the classic transport
        private const val ACK_TIMEOUT_MS = 100L
        private const val BATTERY_PERIOD_MS = 60_000L

        private const val TYPED_QUEUE_MAX = 512
        private const val TYPED_SHIFT = 0x100 // above any usage (max 0x65), so it packs beside it
        private const val TYPED_USAGE_MASK = 0xFF
        private const val LEFT_SHIFT_BIT = 0x02

        /** ATT "Invalid Offset" error code. */
        private const val GATT_INVALID_OFFSET = 0x07
    }
}
