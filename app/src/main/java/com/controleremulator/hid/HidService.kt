package com.controleremulator.hid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.controleremulator.R
import com.controleremulator.ui.Prefs

/**
 * Owns the active [HidTransport] (classic or Xbox LE, chosen by [Prefs.controllerType]) so the link survives the screen turning off
 * or the activity being destroyed mid-game.
 *
 * Usage: activities call [start] (so the service is promoted to foreground),
 * then bind and use [LocalBinder.transport]. The service never calls
 * transport.start() itself; the activity owns the permission flow and does that
 * once permissions are granted.
 */
class HidService : Service() {

    inner class LocalBinder : Binder() {
        val transport: HidTransport get() = this@HidService.transport

        /**
         * Stops the current transport and installs the other type, unstarted: the
         * calling screen owns the permission flow, so it calls start() again.
         * Callers must move their own listeners to the new [transport].
         */
        fun switchTo(type: ControllerType) = this@HidService.switchTo(type)
    }

    private val binder = LocalBinder()
    private lateinit var transport: HidTransport
    private var inForeground = false

    /** True while any screen of the app is bound to this service. */
    private var clientsBound = false

    /** Guards [shutDown] against re-entry: stopping the transport publishes IDLE, which calls back here. */
    private var shuttingDown = false

    private val listener = object : HidTransport.Listener {
        override fun onConnectionStateChanged(state: PadConnectionState, detail: String?) {
            // The host dropped while no screen is open: nothing is left worth keeping a
            // foreground service and an ongoing notification for.
            if (!clientsBound && state.isAtRest()) {
                shutDown()
                return
            }
            refreshNotification()
        }
    }

    private fun PadConnectionState.isAtRest(): Boolean =
        this == PadConnectionState.IDLE || this == PadConnectionState.DISCONNECTED ||
            this == PadConnectionState.ERROR || this == PadConnectionState.UNSUPPORTED

    override fun onCreate() {
        super.onCreate()
        transport = createTransport(Prefs(this).controllerType)
        transport.addListener(listener)
        applyPrefs()
        createChannel()
        enterForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> transport.disconnectHost()
            ACTION_STOP -> {
                shutDown()
                return START_NOT_STICKY
            }
        }
        // A fresh start after a shutdown (the app was reopened) must be allowed to run again.
        shuttingDown = false
        // A start request after onCreate may need to re-enter foreground (e.g. permission arrived since).
        if (!inForeground) enterForeground()
        // Not sticky: the Bluetooth registration dies with the process, so a restart would be an empty shell.
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder {
        clientsBound = true
        applyPrefs()
        return binder
    }

    override fun onRebind(intent: Intent?) {
        clientsBound = true
        applyPrefs()
    }

    /**
     * The last screen let go. This used to do nothing, and because the screens
     * *start* the service as well as bind to it, unbinding never stopped it: the
     * service and its "Not started" notification outlived the app indefinitely.
     *
     * Now: with no host connected there is nothing to keep alive, so stop. With
     * a host connected, stay up (the user may be switching apps mid-game); the
     * notification's Stop action and swiping the app away both end it.
     */
    override fun onUnbind(intent: Intent?): Boolean {
        clientsBound = false
        if (transport.connectionState != PadConnectionState.CONNECTED) shutDown()
        return true // so the next bind arrives as onRebind and sets clientsBound again
    }

    /** Swiping the app away from Recents is how people turn an app off. Honour it. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        shutDown()
        super.onTaskRemoved(rootIntent)
    }

    private fun createTransport(type: ControllerType): HidTransport = when (type) {
        ControllerType.CLASSIC -> BluetoothHidTransport(this)
        ControllerType.XBOX_BLE -> BleXboxTransport(this)
    }

    private fun switchTo(type: ControllerType) {
        if (transport.controllerType == type) return
        // Detached first: stop() publishes IDLE, which would otherwise shut the service down.
        transport.removeListener(listener)
        transport.stop()
        transport = createTransport(type)
        transport.addListener(listener)
        applyPrefs()
        refreshNotification()
    }

    /** Settings that live in prefs but act inside a transport. Re-applied on every bind, so a change made in Settings lands. */
    private fun applyPrefs() {
        (transport as? BleXboxTransport)?.setRumbleEnabled(Prefs(this).gameRumble)
    }

    /** Release Bluetooth, drop the notification, and stop. Safe to call repeatedly. */
    private fun shutDown() {
        if (shuttingDown) return
        shuttingDown = true
        transport.stop()
        // stopSelf alone does not remove the notification while a screen is still bound.
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        inForeground = false
        stopSelf()
    }

    override fun onDestroy() {
        transport.removeListener(listener)
        transport.stop()
        super.onDestroy()
    }

    // ---- Foreground / notification ------------------------------------------------

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW, // ongoing status, never a sound or a heads-up
        ).apply {
            description = getString(R.string.notif_channel_description)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun enterForeground() {
        try {
            val n = buildNotification()
            if (Build.VERSION.SDK_INT >= 34) {
                // API 34 requires the type at the call site, and the matching manifest declaration.
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                // Below 34 the manifest's foregroundServiceType is used.
                startForeground(NOTIFICATION_ID, n)
            }
            inForeground = true
        } catch (e: SecurityException) {
            // connectedDevice FGS needs BLUETOOTH_CONNECT granted first on API 34+. Run unpromoted instead of crashing.
            Log.w(TAG, "startForeground refused: ${e.message}")
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (API 31+) when started from the background.
            Log.w(TAG, "startForeground not allowed now: ${e.message}")
        }
    }

    private fun refreshNotification() {
        if (shuttingDown) return
        if (!inForeground) {
            // Permission may have been granted since the first attempt.
            enterForeground()
            return
        }
        try {
            // Same id replaces the foreground notification in place. If POST_NOTIFICATIONS is denied
            // the platform just does not show it; the service keeps running.
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
        } catch (e: RuntimeException) {
            Log.w(TAG, "notification update failed: ${e.message}")
        }
    }

    private fun statusText(): String = when (transport.connectionState) {
        PadConnectionState.CONNECTED -> getString(R.string.state_connected, transport.connectedHostName ?: "host")
        PadConnectionState.CONNECTING -> getString(R.string.state_connecting)
        PadConnectionState.WAITING_FOR_HOST -> getString(R.string.state_waiting)
        PadConnectionState.REGISTERING -> getString(R.string.state_registering)
        PadConnectionState.DISCONNECTED -> getString(R.string.state_disconnected)
        PadConnectionState.BLOCKED -> getString(R.string.state_blocked)
        PadConnectionState.UNSUPPORTED, PadConnectionState.ERROR -> getString(R.string.state_error)
        PadConnectionState.IDLE -> getString(R.string.state_idle)
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        // Tap opens the app via its launcher intent, so this file does not depend on activity class names.
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, flags)
        }

        val disconnect = PendingIntent.getService(
            this, 1,
            Intent(this, HidService::class.java).setAction(ACTION_DISCONNECT),
            flags,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (open != null) builder.setContentIntent(open)
        // Only offer Disconnect when there is something to disconnect from.
        if (transport.connectionState == PadConnectionState.CONNECTED) {
            builder.addAction(0, getString(R.string.pair_disconnect), disconnect)
        }
        // Always offer a way to turn it off: an ongoing notification with no off switch
        // is how this service used to feel unkillable.
        val stop = PendingIntent.getService(
            this, 2,
            Intent(this, HidService::class.java).setAction(ACTION_STOP),
            flags,
        )
        builder.addAction(0, getString(R.string.notif_stop), stop)
        return builder.build()
    }

    companion object {
        private const val TAG = "HidService"
        private const val CHANNEL_ID = "hid_link"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_DISCONNECT = "com.controleremulator.action.DISCONNECT"
        const val ACTION_STOP = "com.controleremulator.action.STOP"

        /** Starts the service as a foreground service. Call from the UI while the app is visible. */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, HidService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, HidService::class.java))
        }

        /** True when the notification permission is granted (always true below API 33). */
        fun notificationsAllowed(context: Context): Boolean =
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
    }
}
