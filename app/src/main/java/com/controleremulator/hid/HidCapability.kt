package com.controleremulator.hid

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Preflight: can this phone act as a Bluetooth HID device at all?
 *
 * Two of the checks here ([check]) can be done up front. The last two
 * ([Reason.PROXY_UNAVAILABLE], [Reason.REGISTER_REJECTED]) can only be learned by
 * actually trying, so the transport reports them back through [failure].
 *
 * The result is split on whether retrying can help:
 *  - [Result.Unsupported] is terminal. Nothing the user or the app does fixes
 *    it; the screen should say so and offer the diagnostic.
 *  - [Result.Blocked] is transient. Turn Bluetooth on, grant permission, retry.
 */
object HidCapability {

    enum class Reason(val terminal: Boolean) {
        API_TOO_LOW(true),
        NO_ADAPTER(true),
        BLUETOOTH_OFF(false),
        PERMISSIONS_MISSING(false),

        /** getProfileProxy returned false or the proxy never arrived: no HID Device profile. */
        PROXY_UNAVAILABLE(true),

        /**
         * registerApp returned false. The design treats this as "the phone cannot
         * do this". ASSUMPTION: it could in principle also mean another app holds
         * the HID Device registration; the spec treats it as terminal anyway, and
         * the diagnostic string says which path produced it.
         */
        REGISTER_REJECTED(true),

        /** LE: no advertiser, or the chip cannot advertise a connectable peripheral. */
        LE_ADVERTISING_UNSUPPORTED(true),

        /** LE: openGattServer returned null, so this phone cannot host a GATT server. */
        GATT_SERVER_UNAVAILABLE(true),

        /** LE: Android refused to add one of the DIS, Battery or HID services. */
        GATT_SERVICE_REJECTED(true),
    }

    sealed class Result {
        object Ready : Result()

        /**
         * @property userMessage plain-language explanation for the screen.
         * @property diagnostic technical text intended to be copied to the clipboard.
         */
        sealed class Failed(
            val reason: Reason,
            val userMessage: String,
            val diagnostic: String,
        ) : Result()

        /** Terminal: this phone cannot be a controller. Maps to PadConnectionState.UNSUPPORTED. */
        class Unsupported(reason: Reason, userMessage: String, diagnostic: String) :
            Failed(reason, userMessage, diagnostic)

        /** Transient: fixable by the user. Maps to PadConnectionState.BLOCKED. */
        class Blocked(reason: Reason, userMessage: String, diagnostic: String) :
            Failed(reason, userMessage, diagnostic)
    }

    /** Runtime permissions this feature needs on this API level. Empty below API 31. */
    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            // Below 31 the legacy BLUETOOTH / BLUETOOTH_ADMIN are install-time only.
            emptyArray()
        }

    fun missingPermissions(context: Context): List<String> =
        requiredPermissions().filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }

    fun adapterOrNull(context: Context): BluetoothAdapter? =
        (context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    /** The checks that can be made without touching the HID profile. */
    fun check(context: Context): Result {
        if (Build.VERSION.SDK_INT < 28) {
            return Result.Unsupported(
                Reason.API_TOO_LOW,
                "This needs Android 9 or newer. Earlier versions cannot act as a Bluetooth controller.",
                diagnostic(context, Reason.API_TOO_LOW, null),
            )
        }
        val adapter = adapterOrNull(context)
        if (adapter == null) {
            return Result.Unsupported(
                Reason.NO_ADAPTER,
                "This device has no Bluetooth, so it cannot act as a controller.",
                diagnostic(context, Reason.NO_ADAPTER, null),
            )
        }
        val missing = missingPermissions(context)
        if (missing.isNotEmpty()) {
            return Result.Blocked(
                Reason.PERMISSIONS_MISSING,
                "Bluetooth permission is needed so this phone can appear as a gamepad.",
                diagnostic(context, Reason.PERMISSIONS_MISSING, "missing=" + missing.joinToString { it.substringAfterLast('.') }),
            )
        }
        // isEnabled needs BLUETOOTH_CONNECT on API 31+, hence after the permission check.
        val enabled = try {
            adapter.isEnabled
        } catch (e: SecurityException) {
            return Result.Blocked(
                Reason.PERMISSIONS_MISSING,
                "Bluetooth permission is needed so this phone can appear as a gamepad.",
                diagnostic(context, Reason.PERMISSIONS_MISSING, "SecurityException: ${e.message}"),
            )
        }
        if (!enabled) {
            return Result.Blocked(
                Reason.BLUETOOTH_OFF,
                "Bluetooth is turned off. Turn it on and try again.",
                diagnostic(context, Reason.BLUETOOTH_OFF, null),
            )
        }
        return Result.Ready
    }

    /**
     * [check] plus what the LE peripheral role needs. Advertising support is only
     * knowable with Bluetooth on, hence after the basic checks.
     */
    fun checkLe(context: Context): Result {
        val basic = check(context)
        if (basic !is Result.Ready) return basic
        val adapter = adapterOrNull(context) ?: return failure(context, Reason.NO_ADAPTER)
        return try {
            val hasAdvertiser = adapter.bluetoothLeAdvertiser != null
            val multi = adapter.isMultipleAdvertisementSupported
            if (!hasAdvertiser || !multi) {
                failure(context, Reason.LE_ADVERTISING_UNSUPPORTED, "advertiser=$hasAdvertiser multiAdv=$multi")
            } else Result.Ready
        } catch (e: SecurityException) {
            failure(context, Reason.PERMISSIONS_MISSING, "SecurityException: ${e.message}")
        }
    }

    /** Builds the result for a failure that is only discoverable by attempting registration. */
    fun failure(context: Context, reason: Reason, detail: String? = null): Result.Failed {
        val message = when (reason) {
            Reason.PROXY_UNAVAILABLE ->
                "This phone does not offer the Bluetooth HID Device profile, which is what lets a phone act as a gamepad. " +
                    "This is a limitation of the phone, not of the app, and there is no setting that turns it on."
            Reason.REGISTER_REJECTED ->
                "This phone's Bluetooth refused to register as a gamepad. " +
                    "Most likely it does not properly support the HID Device profile. " +
                    "This is a limitation of the phone, not of the app."
            Reason.LE_ADVERTISING_UNSUPPORTED ->
                "This phone cannot advertise over Bluetooth LE as a peripheral, which Xbox mode needs. " +
                    "This is a limitation of the phone, not of the app. Generic (classic) mode may still work."
            Reason.GATT_SERVER_UNAVAILABLE ->
                "This phone could not start a Bluetooth LE GATT server, which Xbox mode needs. " +
                    "This is a limitation of the phone, not of the app. Generic (classic) mode may still work."
            Reason.GATT_SERVICE_REJECTED ->
                "This phone's Bluetooth refused the Xbox controller services. " +
                    "This is a limitation of the phone, not of the app. Generic (classic) mode may still work."
            else -> "Bluetooth controller mode is unavailable."
        }
        val diag = diagnostic(context, reason, detail)
        return if (reason.terminal) Result.Unsupported(reason, message, diag)
        else Result.Blocked(reason, message, diag)
    }

    /** Multi-line text a user can paste into a bug report. */
    fun diagnostic(context: Context, reason: Reason, detail: String?): String {
        val adapter = adapterOrNull(context)
        val hasBtFeature = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
        val hasLeFeature = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        val state = try {
            adapter?.state?.toString() ?: "no adapter"
        } catch (e: SecurityException) {
            "SecurityException"
        }
        return buildString {
            appendLine("Controller Emulator HID diagnostic")
            appendLine("result: $reason (${if (reason.terminal) "terminal" else "transient"})")
            if (detail != null) appendLine("detail: $detail")
            appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("fingerprint: ${Build.FINGERPRINT}")
            appendLine("feature.bluetooth: $hasBtFeature")
            appendLine("feature.bluetooth_le: $hasLeFeature")
            appendLine("adapter.present: ${adapter != null}")
            appendLine("adapter.state: $state")
            val missing = missingPermissions(context)
            appendLine("permissions.missing: ${if (missing.isEmpty()) "none" else missing.joinToString()}")
        }
    }
}
