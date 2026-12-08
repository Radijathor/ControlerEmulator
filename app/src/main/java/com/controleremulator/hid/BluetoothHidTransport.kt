package com.controleremulator.hid

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.controleremulator.keymap.KeyMap
import com.controleremulator.keymap.KeyMapper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

/**
 * [HidTransport] over the Android Bluetooth HID Device profile.
 *
 * Threading, as laid out in the design:
 *  - [submit] runs on the UI thread. It copies the newest [PadState] into a
 *    one-slot mailbox under [lock] and returns; it never blocks on the radio.
 *  - One dedicated sender thread owns every sendReport call. It wakes at 100 Hz
 *    (or immediately on a digital edge), copies the mailbox out under the same
 *    lock, encodes, and skips the send if the bytes match the last report sent.
 *  - Bluetooth callbacks and listener notifications run on the main thread.
 *
 * Every Bluetooth call is wrapped so a SecurityException (permission revoked
 * mid-session) becomes a BLOCKED state instead of a crash.
 */
@SuppressLint("MissingPermission") // SecurityException is caught around every call via guarded().
class BluetoothHidTransport(context: Context) : HidTransport {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { mainHandler.post(it) }
    private val listeners = CopyOnWriteArrayList<HidTransport.Listener>()

    // ---- observable state (written on any thread, read anywhere) ----------
    @Volatile private var state: PadConnectionState = PadConnectionState.IDLE
    @Volatile private var hostName: String? = null
    @Volatile private var error: String? = null

    /** Terminal/transient failure with its diagnostic, for the "copy diagnostic" button. */
    @Volatile override var lastFailure: HidCapability.Result.Failed? = null
        private set

    override val controllerType: ControllerType get() = ControllerType.CLASSIC
    override val supportsKeyboard: Boolean get() = true
    override val canInitiateConnection: Boolean get() = true
    override val connectionState: PadConnectionState get() = state
    override val connectedHostName: String? get() = hostName
    override val lastError: String? get() = error

    /** Address of the last host that connected, or null. Lets the UI offer "Reconnect to X". */
    override val lastHostAddress: String? get() = prefs.getString(KEY_LAST_ADDRESS, null)
    override val lastHostName: String? get() = prefs.getString(KEY_LAST_NAME, null)

    // ---- Bluetooth objects (main thread, except hidDevice/connectedDevice which the sender reads) ----
    private var started = false
    private var registered = false
    private var everConnected = false
    private var pendingConnectAddress: String? = null
    private var proxyTimeout: Runnable? = null
    @Volatile private var hidDevice: BluetoothHidDevice? = null
    @Volatile private var connectedDevice: BluetoothDevice? = null

    // ---- mailbox + sender thread ------------------------------------------
    private val lock = Object()
    private val mailbox = PadState()      // guarded by lock
    private var edgePending = false       // guarded by lock: digital change, send now
    private var forceSend = false         // guarded by lock: send even if bytes are unchanged
    // Typed keystrokes (usage, with TYPED_SHIFT set when LeftShift is held), oldest first.
    private val typedQueue = java.util.ArrayDeque<Int>() // guarded by lock
    private var typedOverflowLogged = false              // guarded by lock
    private var senderThread: Thread? = null
    @Volatile private var senderRunning = false

    // ---- output mode (written on the UI thread, read by the sender) ------------
    @Volatile private var mode: OutputMode = OutputMode.GAMEPAD
    @Volatile private var keyMap: KeyMap = KeyMap.DEFAULT
    @Volatile private var keepAlive = false

    /** nanoTime of the newest bridge heartbeat; 0 = none since the host connected. */
    @Volatile private var bridgeHeartbeatAt = 0L

    /** Written by the sender thread only: whether the last tick selected the bridge wire. */
    @Volatile private var bridgeLive = false

    /** Last keyboard data actually sent, for GET_REPORT. Replaced whole, never mutated. */
    @Volatile private var lastKeyboardReport = ByteArray(HidDescriptor.KEYBOARD_REPORT_SIZE)

    override val outputMode: OutputMode get() = mode
    override val bridgeActive: Boolean get() = bridgeLive

    // ---- Public API ----------------------------------------------------------

    override fun start() {
        if (started) return
        if (state == PadConnectionState.UNSUPPORTED) {
            // Terminal: no retry fixes it. Re-publish the state so a late listener sees it.
            publish(PadConnectionState.UNSUPPORTED, error)
            return
        }
        val pre = HidCapability.check(appContext)
        if (pre is HidCapability.Result.Failed) {
            fail(pre)
            return
        }

        started = true
        error = null
        lastFailure = null
        publish(PadConnectionState.REGISTERING, null)

        val adapter = HidCapability.adapterOrNull(appContext)
        if (adapter == null) { // check() already covered this; belt and braces.
            started = false
            fail(HidCapability.failure(appContext, HidCapability.Reason.NO_ADAPTER))
            return
        }

        val ok = guarded { adapter.getProfileProxy(appContext, profileListener, BluetoothProfile.HID_DEVICE) }
        if (ok == false) {
            // The platform says it has no HID Device profile.
            started = false
            fail(HidCapability.failure(appContext, HidCapability.Reason.PROXY_UNAVAILABLE, "getProfileProxy returned false"))
            return
        }
        if (ok == null) { started = false; return } // SecurityException, already published as BLOCKED

        // On some phones the callback simply never arrives. Do not wait forever.
        val timeout = Runnable {
            if (hidDevice == null && started) {
                started = false
                fail(HidCapability.failure(appContext, HidCapability.Reason.PROXY_UNAVAILABLE, "proxy not delivered within ${PROXY_TIMEOUT_MS} ms"))
            }
        }
        proxyTimeout = timeout
        mainHandler.postDelayed(timeout, PROXY_TIMEOUT_MS)

        startSender()
    }

    override fun stop() {
        proxyTimeout?.let { mainHandler.removeCallbacks(it) }
        proxyTimeout = null
        stopSender()
        val dev = hidDevice
        if (dev != null) {
            guarded {
                connectedDevice?.let { dev.disconnect(it) }
                if (registered) dev.unregisterApp()
            }
            guarded { HidCapability.adapterOrNull(appContext)?.closeProfileProxy(BluetoothProfile.HID_DEVICE, dev) }
        }
        hidDevice = null
        connectedDevice = null
        registered = false
        started = false
        pendingConnectAddress = null
        hostName = null
        resetMailbox()
        bridgeHeartbeatAt = 0L
        // A terminal verdict is sticky; everything else returns to a clean slate.
        if (state != PadConnectionState.UNSUPPORTED) publish(PadConnectionState.IDLE, null)
    }

    override fun submit(state: PadState) {
        synchronized(lock) {
            // Compare before overwrite so a button edge wakes the sender immediately.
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
        // No wake-up needed: the sender already ticks at 100 Hz and checks this every tick.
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

    override fun setOutput(mode: OutputMode, keyMap: KeyMap) {
        val modeChanged = this.mode != mode
        val mapChanged = this.keyMap != keyMap
        this.keyMap = keyMap
        this.mode = mode
        if (!modeChanged && !mapChanged) return
        synchronized(lock) {
            edgePending = true
            if (modeChanged) forceSend = true
            lock.notify()
        }
    }

    override fun reconnectLastHost() {
        connectTo(lastHostAddress ?: return)
    }

    override fun pairedHosts(): List<PairedHost> {
        val adapter = HidCapability.adapterOrNull(appContext) ?: return emptyList()
        val last = lastHostAddress
        // Bonded-device listing needs BLUETOOTH_CONNECT on API 31+; guarded() maps a denial to BLOCKED.
        val hosts = guarded {
            adapter.bondedDevices.map {
                PairedHost(name = it.name ?: it.address, address = it.address, isLastUsed = it.address == last)
            }
        } ?: return emptyList()
        return hosts.sortedWith(compareByDescending<PairedHost> { it.isLastUsed }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    override fun connectTo(address: String) {
        val dev = hidDevice
        if (dev == null || !registered) {
            // Not ready yet: remember which device was meant and connect once registration completes.
            pendingConnectAddress = address
            start()
            return
        }
        val adapter = HidCapability.adapterOrNull(appContext) ?: return
        guarded {
            val host = adapter.getRemoteDevice(address)
            publish(PadConnectionState.CONNECTING, null)
            if (!dev.connect(host)) {
                // Not necessarily fatal: the host may simply be out of range.
                publish(
                    PadConnectionState.WAITING_FOR_HOST,
                    "Couldn't reach ${host.name ?: address}. Make sure it is switched on and nearby.",
                )
            }
        }
    }

    override fun disconnectHost() {
        val dev = hidDevice ?: return
        val host = connectedDevice ?: return
        resetMailbox() // do not leave anything held while the link goes down
        guarded { dev.disconnect(host) }
    }

    override fun addListener(listener: HidTransport.Listener) {
        listeners.addIfAbsent(listener)
    }

    override fun removeListener(listener: HidTransport.Listener) {
        listeners.remove(listener)
    }

    // ---- Profile proxy ----------------------------------------------------------

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            mainHandler.post {
                proxyTimeout?.let { mainHandler.removeCallbacks(it) }
                proxyTimeout = null
                if (!started) {
                    // stop() ran while the proxy was in flight; give it straight back.
                    guarded { HidCapability.adapterOrNull(appContext)?.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy) }
                    return@post
                }
                val dev = proxy as BluetoothHidDevice
                hidDevice = dev
                registerWith(dev)
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            mainHandler.post {
                Log.w(TAG, "HID_DEVICE proxy disconnected")
                hidDevice = null
                registered = false
                connectedDevice = null
                hostName = null
                resetMailbox()
                bridgeHeartbeatAt = 0L
                if (started) {
                    started = false
                    publish(PadConnectionState.ERROR, "The Bluetooth service stopped. Try again.")
                }
            }
        }
    }

    private fun registerWith(dev: BluetoothHidDevice) {
        val sdp = BluetoothHidDeviceAppSdpSettings(
            SDP_NAME,
            SDP_DESCRIPTION,
            SDP_PROVIDER,
            // Subclass byte = SUBCLASS1_KEYBOARD | SUBCLASS2_GAMEPAD: the device is both now.
            // ASSUMPTION: hosts that show an icon/category use this; the descriptor is what actually matters.
            (BluetoothHidDevice.SUBCLASS1_KEYBOARD.toInt() or BluetoothHidDevice.SUBCLASS2_GAMEPAD.toInt()).toByte(),
            HidDescriptor.BYTES,
        )
        // QoS null = platform defaults, per the design; revisit only if latency measures badly.
        val accepted = guarded { dev.registerApp(sdp, null, null, mainExecutor, hidCallback) }
        if (accepted == false) {
            started = false
            fail(HidCapability.failure(appContext, HidCapability.Reason.REGISTER_REJECTED, "registerApp returned false"))
        }
        // true only means the request was queued; onAppStatusChanged reports the outcome.
    }

    // ---- Bluetooth callbacks (main thread via mainExecutor) -------------------------

    private val hidCallback = object : BluetoothHidDevice.Callback() {

        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            Log.i(TAG, "onAppStatusChanged registered=$registered plugged=${pluggedDevice?.address}")
            this@BluetoothHidTransport.registered = registered
            if (registered) {
                // If a host was already connected at registration time, a connection callback follows.
                if (pluggedDevice == null) publish(PadConnectionState.WAITING_FOR_HOST, null)
                pendingConnectAddress?.let {
                    pendingConnectAddress = null
                    connectTo(it)
                }
            } else if (started) {
                started = false
                connectedDevice = null
                publish(PadConnectionState.IDLE, null)
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, newState: Int) {
            Log.i(TAG, "onConnectionStateChanged device=${device?.address} state=$newState")
            when (newState) {
                BluetoothProfile.STATE_CONNECTING -> publish(PadConnectionState.CONNECTING, null)
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedDevice = device
                    everConnected = true
                    hostName = guarded { device?.name }
                    if (device != null) {
                        prefs.edit()
                            .putString(KEY_LAST_ADDRESS, device.address)
                            .putString(KEY_LAST_NAME, hostName)
                            .apply()
                    }
                    synchronized(lock) {
                        // Send one report straight away so the host starts from a known state.
                        forceSend = true
                        edgePending = true
                        lock.notify()
                    }
                    publish(PadConnectionState.CONNECTED, hostName)
                }
                BluetoothProfile.STATE_DISCONNECTING -> { /* wait for DISCONNECTED */ }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    val wasOurHost = device == null || device == connectedDevice
                    if (wasOurHost) {
                        connectedDevice = null
                        hostName = null
                        // Anything still held would be stuck on the next connection.
                        resetMailbox()
                        bridgeHeartbeatAt = 0L // a new connection starts as gamepad until the bridge speaks again
                        publish(
                            if (everConnected && registered) PadConnectionState.DISCONNECTED
                            else PadConnectionState.WAITING_FOR_HOST,
                            null,
                        )
                    }
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            Log.i(TAG, "onGetReport type=$type id=$id bufferSize=$bufferSize")
            val dev = hidDevice ?: return
            if (device == null) return
            if (type == BluetoothHidDevice.REPORT_TYPE_INPUT && id.toInt() == HidDescriptor.KEYBOARD_REPORT_ID) {
                guarded { dev.replyReport(device, type, id, lastKeyboardReport) }
            } else if (type == BluetoothHidDevice.REPORT_TYPE_INPUT && (id.toInt() == HidDescriptor.REPORT_ID || id.toInt() == 0)) {
                // ASSUMPTION: a host asking with id 0 wants our only input report. Data excludes the ID byte.
                val snapshot = PadState()
                synchronized(lock) { snapshot.copyFrom(mailbox) }
                val enc = HidReportEncoder()
                enc.encode(snapshot)
                guarded { dev.replyReport(device, type, id, enc.payload()) }
            } else if (type == BluetoothHidDevice.REPORT_TYPE_INPUT && id.toInt() == HidDescriptor.BRIDGE_REPORT_ID) {
                val snapshot = PadState()
                synchronized(lock) { snapshot.copyFrom(mailbox) }
                val enc = HidReportEncoder()
                enc.encode(snapshot)
                guarded { dev.replyReport(device, type, id, enc.payload()) }
            } else {
                guarded { dev.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID) }
            }
        }

        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            val dev = hidDevice ?: return
            if (device == null) return
            if (type == BluetoothHidDevice.REPORT_TYPE_OUTPUT && id.toInt() == HidDescriptor.BRIDGE_REPORT_ID) {
                // The bridge's fallback when WriteFile is refused (HidD_SetOutputReport). It
                // must be answered or the host's call fails and the bridge gives up on us.
                Log.d(TAG, "bridge heartbeat (set report)")
                if (isHeartbeat(data)) noteHeartbeat()
                guarded { dev.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS) }
                return
            }
            // Only the bridge output report is declared, so nothing else here is understood.
            Log.i(TAG, "onSetReport type=$type id=$id len=${data?.size}")
            guarded { dev.reportError(device, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ) }
        }

        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
            Log.i(TAG, "onSetProtocol protocol=$protocol")
            // Boot protocol is not supported: Windows, Android and Linux all use report protocol.
        }

        override fun onInterruptData(device: BluetoothDevice?, reportId: Byte, data: ByteArray?) {
            // Host-to-device output on the interrupt channel. Heartbeats arrive here twice a
            // second, so they are not logged at INFO.
            if (reportId.toInt() == HidDescriptor.BRIDGE_REPORT_ID && isHeartbeat(data)) {
                Log.d(TAG, "bridge heartbeat (interrupt)")
                noteHeartbeat()
            } else {
                Log.i(TAG, "onInterruptData reportId=$reportId len=${data?.size}")
            }
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice?) {
            Log.i(TAG, "onVirtualCableUnplug device=${device?.address}")
            // The host forgot us, so a saved reconnect address would only fail.
            prefs.edit().remove(KEY_LAST_ADDRESS).remove(KEY_LAST_NAME).apply()
            connectedDevice = null
            hostName = null
            resetMailbox()
            bridgeHeartbeatAt = 0L
            publish(if (registered) PadConnectionState.DISCONNECTED else PadConnectionState.IDLE, null)
        }
    }

    // ---- Sender thread -----------------------------------------------------------

    private fun startSender() {
        if (senderRunning) return
        senderRunning = true
        senderThread = Thread({ senderLoop() }, "hid-sender").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    private fun stopSender() {
        senderRunning = false
        synchronized(lock) { lock.notifyAll() }
        senderThread = null // daemon thread exits on its own; no join so the UI thread never waits
    }

    private fun senderLoop() {
        val local = PadState()
        val encoder = HidReportEncoder()
        val lastSent = ByteArray(HidDescriptor.REPORT_SIZE)
        var haveLast = false
        val mapper = KeyMapper()
        val kbState = KeyboardState()
        val kbBytes = ByteArray(HidDescriptor.KEYBOARD_REPORT_SIZE)
        val lastKbSent = ByteArray(HidDescriptor.KEYBOARD_REPORT_SIZE)
        var haveLastKb = false
        val lastBridgeSent = ByteArray(HidDescriptor.BRIDGE_INPUT_SIZE)
        var haveLastBridge = false
        // The channel this connection last sent on; null while not connected.
        var sentWire: Wire? = null
        // nanoTime of the last report that went out, so the keep-alive knows when one is due.
        var lastSendAt = 0L
        // True between a typed key's press report and its release, which goes out next tick.
        var typedPressed = false
        var nextTick = System.nanoTime() + TICK_NANOS

        while (senderRunning) {
            // Initialised rather than merely declared: kotlin.synchronized carries no
            // callsInPlace contract, so the compiler cannot prove the block below ran
            // and would reject a read of an only-conditionally-assigned local.
            var forced = false
            synchronized(lock) {
                // Sleep until the next tick, or until submit() flags a digital edge.
                while (senderRunning && !edgePending) {
                    val remaining = nextTick - System.nanoTime()
                    if (remaining <= 0) break
                    try {
                        lock.wait(remaining / 1_000_000L, (remaining % 1_000_000L).toInt())
                    } catch (e: InterruptedException) {
                        return
                    }
                }
                // Critical section is just this copy.
                local.copyFrom(mailbox)
                edgePending = false
                forced = forceSend
                forceSend = false
            }
            val now = System.nanoTime()
            if (now >= nextTick) {
                nextTick += TICK_NANOS
                if (nextTick < now) nextTick = now + TICK_NANOS // fell behind: do not burst to catch up
            }

            val dev = hidDevice
            val host = connectedDevice
            if (dev == null || host == null) {
                haveLast = false // the next connection must send even an all-rest report
                haveLastKb = false
                haveLastBridge = false
                sentWire = null
                setBridgeLive(false)
                mapper.reset()
                typedPressed = false
                synchronized(lock) {
                    typedQueue.clear()
                    typedOverflowLogged = false
                }
                continue
            }

            val want = WireSelect.select(mode, bridgeHeartbeatAt, now)
            val map = keyMap
            val previous = sentWire

            if (previous != null && previous != want) {
                // Put the outgoing channel at rest so nothing stays held on the host.
                when (previous) {
                    Wire.GAMEPAD -> {
                        encoder.encode(PadState())
                        guarded { dev.sendReport(host, HidDescriptor.REPORT_ID, encoder.payload()) }
                    }
                    Wire.KEYBOARD -> {
                        java.util.Arrays.fill(kbBytes, 0)
                        guarded { dev.sendReport(host, HidDescriptor.KEYBOARD_REPORT_ID, kbBytes) }
                        lastKeyboardReport = ByteArray(HidDescriptor.KEYBOARD_REPORT_SIZE)
                    }
                    Wire.BRIDGE -> {
                        encoder.encode(PadState())
                        guarded { dev.sendReport(host, HidDescriptor.BRIDGE_REPORT_ID, encoder.payload()) }
                    }
                }
                mapper.reset()
                haveLast = false
                haveLastKb = false
                haveLastBridge = false
            } else if (previous == null && want != Wire.GAMEPAD) {
                // A host that never received a gamepad report assumes all zeros, which in
                // this descriptor is both sticks pinned up-left and the hat held north.
                encoder.encode(PadState())
                guarded { dev.sendReport(host, HidDescriptor.REPORT_ID, encoder.payload()) }
            }
            sentWire = want
            setBridgeLive(want == Wire.BRIDGE)

            // Typed keys go out on the keyboard report ID whatever the wire, one event per
            // tick: a press, then on the next tick the release, so a repeated letter reaches
            // the host as two separate keystrokes. They skip dedup because "ll" is the same
            // bytes twice and must still be sent twice.
            var typedThisTick = false
            var typedEvent = -1
            if (typedPressed) {
                java.util.Arrays.fill(kbBytes, 0)
                typedPressed = false
                typedThisTick = true
            } else {
                synchronized(lock) {
                    typedEvent = typedQueue.pollFirst() ?: -1
                    if (typedQueue.isEmpty()) typedOverflowLogged = false
                }
                if (typedEvent >= 0) {
                    java.util.Arrays.fill(kbBytes, 0)
                    if (typedEvent and TYPED_SHIFT != 0) kbBytes[0] = HidKeys.modifierBit(HidKeys.LEFT_SHIFT).toByte()
                    kbBytes[2] = (typedEvent and TYPED_USAGE_MASK).toByte()
                    typedPressed = true
                    typedThisTick = true
                }
            }
            if (typedThisTick) {
                guarded { dev.sendReport(host, HidDescriptor.KEYBOARD_REPORT_ID, kbBytes) }
                lastKeyboardReport = kbBytes.copyOf()
                lastSendAt = System.nanoTime()
                // The host's keyboard state is now ours, not the mapper's: resend the mapped one after.
                haveLastKb = false
                if (want == Wire.KEYBOARD) continue
            }

            // An unchanged report is normally skipped, but not when the keep-alive is
            // due: a silent link drops into sniff mode and the next press waits ~0.6 s.
            val keepAliveDue = keepAlive && System.nanoTime() - lastSendAt >= KEEPALIVE_NANOS

            when (want) {
                Wire.GAMEPAD -> {
                    encoder.encode(local)
                    val bytes = encoder.payload()
                    if (!forced && !keepAliveDue && haveLast && bytes.contentEquals(lastSent)) continue

                    // sendReport is a binder call and can be slow; frames submitted meanwhile overwrite the mailbox.
                    val ok = guarded { dev.sendReport(host, HidDescriptor.REPORT_ID, bytes) }
                    if (ok == true) {
                        System.arraycopy(bytes, 0, lastSent, 0, lastSent.size)
                        haveLast = true
                        lastSendAt = System.nanoTime()
                    } else {
                        haveLast = false // retry on the next tick instead of assuming it got through
                    }
                }
                Wire.BRIDGE -> {
                    encoder.encode(local)
                    val bytes = encoder.payload()
                    if (!forced && !keepAliveDue && haveLastBridge && bytes.contentEquals(lastBridgeSent)) continue

                    val ok = guarded { dev.sendReport(host, HidDescriptor.BRIDGE_REPORT_ID, bytes) }
                    if (ok == true) {
                        System.arraycopy(bytes, 0, lastBridgeSent, 0, lastBridgeSent.size)
                        haveLastBridge = true
                        lastSendAt = System.nanoTime()
                    } else {
                        haveLastBridge = false
                    }
                }
                Wire.KEYBOARD -> {
                    mapper.map(local, map, kbState)
                    KeyboardReportEncoder.encode(kbState, kbBytes)
                    if (!forced && !keepAliveDue && haveLastKb && kbBytes.contentEquals(lastKbSent)) continue

                    val ok = guarded { dev.sendReport(host, HidDescriptor.KEYBOARD_REPORT_ID, kbBytes) }
                    if (ok == true) {
                        System.arraycopy(kbBytes, 0, lastKbSent, 0, lastKbSent.size)
                        lastKeyboardReport = kbBytes.copyOf()
                        haveLastKb = true
                        lastSendAt = System.nanoTime()
                    } else {
                        haveLastKb = false
                    }
                }
            }
        }
    }

    /** Sender thread only: records the live wire and tells listeners when bridge-ness flips. */
    private fun setBridgeLive(live: Boolean) {
        if (bridgeLive == live) return
        bridgeLive = live
        mainHandler.post { for (l in listeners) l.onBridgeChanged(live) }
    }

    /**
     * Android's API passes the report ID separately, so the data should be just
     * the payload, [0x01]. Also accept [0x03, 0x01] in case a stack hands over the
     * raw report with its ID still attached: misjudging that would mean every
     * heartbeat is silently ignored and the bridge never engages.
     */
    private fun isHeartbeat(data: ByteArray?): Boolean {
        if (data == null || data.isEmpty()) return false
        if (data[0].toInt() == HidDescriptor.BRIDGE_HEARTBEAT) return true
        return data.size >= 2 &&
            data[0].toInt() == HidDescriptor.BRIDGE_REPORT_ID &&
            data[1].toInt() == HidDescriptor.BRIDGE_HEARTBEAT
    }

    /** Any bridge heartbeat, from either path the host may use to deliver it. */
    private fun noteHeartbeat() {
        val now = System.nanoTime()
        val wasActive = WireSelect.select(OutputMode.GAMEPAD, bridgeHeartbeatAt, now) == Wire.BRIDGE
        bridgeHeartbeatAt = now
        if (wasActive) return
        // Switch now rather than on the next 10 ms tick, and force the first bridge report out.
        synchronized(lock) {
            edgePending = true
            forceSend = true
            lock.notify()
        }
    }

    private fun resetMailbox() {
        synchronized(lock) {
            mailbox.reset()
            edgePending = true // push the zeroed state out now if a host is still attached
            lock.notify()
        }
    }

    // ---- Helpers -------------------------------------------------------------------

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
        private const val TAG = "BluetoothHidTransport"
        private const val PREFS_NAME = "hid_transport"
        private const val KEY_LAST_ADDRESS = "last_host_address"
        private const val KEY_LAST_NAME = "last_host_name"

        private const val SDP_NAME = "Controller Emulator"
        private const val SDP_DESCRIPTION = "Phone gamepad"
        private const val SDP_PROVIDER = "Controller Emulator"

        private const val TICK_NANOS = 10_000_000L // 100 Hz

        private const val TYPED_QUEUE_MAX = 512
        private const val TYPED_SHIFT = 0x100 // above any usage (max 0x65), so it packs beside it
        private const val TYPED_USAGE_MASK = 0xFF

        /**
         * Keep-alive period. Measured on a Galaxy S23 against Windows, first
         * press after 6 s idle: no keep-alive 691 ms late; every 200 ms still
         * 186 ms late, because the stack re-enters sniff between reports. A real
         * controller streams at 100+ Hz; 50 Hz of 10-byte reports is trivial.
         */
        private const val KEEPALIVE_NANOS = 20_000_000L // 20 ms
        private const val PROXY_TIMEOUT_MS = 5_000L
    }
}
