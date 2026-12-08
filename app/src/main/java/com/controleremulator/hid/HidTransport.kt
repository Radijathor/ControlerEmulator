package com.controleremulator.hid

import com.controleremulator.keymap.KeyMap

/**
 * Where the controller link can be. Drives everything the Connect screen shows.
 */
enum class PadConnectionState {
    /**
     * This phone cannot act as a Bluetooth HID device at all. The profile is
     * missing, which happens on some devices even at a supported API level.
     * Terminal: there is no retry that fixes it.
     */
    UNSUPPORTED,

    /** Bluetooth is off, or the needed runtime permissions were not granted. */
    BLOCKED,

    /** Not yet registered as a HID device. */
    IDLE,

    /** Registering with the Bluetooth stack. */
    REGISTERING,

    /** Registered and advertising; waiting for a host to pair or connect. */
    WAITING_FOR_HOST,

    CONNECTING,
    CONNECTED,

    /** Was connected, host went away. Reconnect is available. */
    DISCONNECTED,

    /** Something failed in a way worth showing the user. */
    ERROR,
}

/**
 * What the pad's input is sent as. The device always presents both a gamepad
 * and a keyboard to the host; this only chooses which of the two carries input.
 * The other one sits at rest.
 */
enum class OutputMode { GAMEPAD, KEYBOARD }

/** A device this phone is already paired with, and so could connect to as a host. */
data class PairedHost(val name: String, val address: String, val isLastUsed: Boolean)

/**
 * The only thing the input layer knows about getting input off the device.
 *
 * Kept as an interface because the chosen design (Bluetooth HID) is one of three
 * that were considered, and the rejected Wi-Fi transport remains a plausible
 * later addition. Keeping this seam means adding it is a bounded job rather than
 * a rewrite: nothing above this line mentions Bluetooth.
 */
interface HidTransport {

    /** Which kind of controller this transport presents. */
    val controllerType: ControllerType

    /** Whether keyboard output ([OutputMode.KEYBOARD]) exists on this transport. */
    val supportsKeyboard: Boolean

    /**
     * Whether [typeKeys] reaches the host. Separate from [supportsKeyboard]:
     * Xbox mode can type text through its keyboard report without offering the
     * sticks-as-keys output mode.
     */
    val supportsTyping: Boolean get() = supportsKeyboard

    /**
     * Whether the phone can dial a host ([connectTo], [reconnectLastHost]). False
     * for LE, where the phone is the peripheral and only advertises.
     */
    val canInitiateConnection: Boolean

    /** Name and address of the last host that connected, for a reconnect hint; null if none. */
    val lastHostName: String?
    val lastHostAddress: String?

    /** The failure behind a BLOCKED or UNSUPPORTED state, with its diagnostic. */
    val lastFailure: HidCapability.Result.Failed?

    val connectionState: PadConnectionState

    /** Human-readable name of the connected host, when there is one. */
    val connectedHostName: String?

    /** Last error worth showing, when [connectionState] is ERROR or UNSUPPORTED. */
    val lastError: String?

    /** Begin: acquire the profile proxy and register. Safe to call twice. */
    fun start()

    /** Unregister and release. Safe to call when never started. */
    fun stop()

    /**
     * Hand over the current input.
     *
     * Must be non-blocking and safe to call from the UI thread on every touch
     * event. Implementations coalesce: holding only the newest state, because a
     * late report is worthless and queueing stale ones only adds latency.
     */
    fun submit(state: PadState)

    /** Which of [OutputMode] input currently goes out as. */
    val outputMode: OutputMode

    /**
     * True while input goes out on the PC bridge channel instead of the plain
     * gamepad, because a bridge on the host is sending heartbeats.
     */
    val bridgeActive: Boolean

    /**
     * Choose what input is sent as, and the key map keyboard mode uses.
     *
     * Safe from the UI thread and cheap to call repeatedly with the same values.
     * On a mode change the implementation must first put the outgoing device at
     * rest (centred gamepad, or no keys held), so nothing stays held on the host
     * when it stops receiving updates.
     */
    fun setOutput(mode: OutputMode, keyMap: KeyMap)

    /**
     * While enabled, re-send the current report about 50 times a second even
     * when nothing has changed.
     *
     * Without it the radio link goes quiet between presses and the phone's
     * Bluetooth stack drops it into sniff mode. Waking from sniff was measured
     * at ~630 ms on a Galaxy S23, and the first press after a pause waited for
     * it: arriving late, with its release in the same burst, so a held press
     * became a 1 ms tap. Real controllers avoid this by streaming constantly.
     *
     * Measured first press after 6 s idle: 691 ms without it, 186 ms with a
     * report every 200 ms (the stack re-enters sniff between reports), 20 ms
     * with one every 20 ms. Enable it only while the pad is on screen.
     */
    fun setKeepAlive(enabled: Boolean)

    /**
     * Type these keys on the host, each as a distinct press then release.
     * Does nothing when there is no keyboard to type on or no host connected.
     */
    fun typeKeys(strokes: List<KeyStroke>) {}

    /** Send [count] Backspace presses; same rules as [typeKeys]. */
    fun pressBackspace(count: Int) {}

    /** Try to reconnect to the host that was last connected. */
    fun reconnectLastHost()

    /**
     * Devices this phone is already bonded with, last-used first. Empty when the
     * list cannot be read (no permission, no adapter).
     */
    fun pairedHosts(): List<PairedHost>

    /** Ask this phone to open the gamepad link to an already-paired host. */
    fun connectTo(address: String)

    /** Drop the current host connection without unregistering. */
    fun disconnectHost()

    fun addListener(listener: Listener)

    fun removeListener(listener: Listener)

    interface Listener {
        fun onConnectionStateChanged(state: PadConnectionState, detail: String?)

        /** The PC bridge took over (or gave back) the gamepad output. Main thread. */
        fun onBridgeChanged(active: Boolean) {}
    }
}
