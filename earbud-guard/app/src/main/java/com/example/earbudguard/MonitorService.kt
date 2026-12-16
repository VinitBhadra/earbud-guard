package com.example.earbudguard

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * User-started foreground watcher. It listens for the selected paired device's
 * ACL link events and, where available, LE Audio profile events; it records the
 * phone's location when Android reports a disconnect.
 */
class MonitorService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false
    private var selectedAddress: String? = null
    private var selectedName: String = "Bluetooth earbuds"
    private var alertSentForThisConnection = false

    private val disconnectCheck = Runnable {
        if (!alertSentForThisConnection && !selectedAddress.isNullOrBlank()) {
            alertSentForThisConnection = true
            captureLocationAndAlert(System.currentTimeMillis())
        }
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = bluetoothDeviceExtra(intent) ?: return
            val address = try {
                device.address
            } catch (_: SecurityException) {
                null
            }
            if (address != selectedAddress) return

            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> markConnected()
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> scheduleDisconnectAlert()
                LE_AUDIO_CONNECTION_STATE_CHANGED -> {
                    when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)) {
                        BluetoothProfile.STATE_CONNECTED -> markConnected()
                        BluetoothProfile.STATE_DISCONNECTED -> scheduleDisconnectAlert()
                    }
                }
            }
        }
    }

    private fun markConnected() {
        handler.removeCallbacks(disconnectCheck)
        alertSentForThisConnection = false
        updateOngoingNotification()
    }

    private fun scheduleDisconnectAlert() {
        // Brief debounce avoids an alert for a fast reconnect or a transient link flap.
        handler.removeCallbacks(disconnectCheck)
        handler.postDelayed(disconnectCheck, DISCONNECT_DEBOUNCE_MS)
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                addAction(LE_AUDIO_CONNECTION_STATE_CHANGED)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Bluetooth broadcasts originate outside this app; ACL actions are system protected.
            registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(bluetoothReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = Prefs.get(this)
        selectedAddress = intent?.getStringExtra(MonitorContract.EXTRA_ADDRESS)
            ?: prefs.getString(Prefs.KEY_TARGET_ADDRESS, null)
        selectedName = intent?.getStringExtra(MonitorContract.EXTRA_NAME)
            ?: prefs.getString(Prefs.KEY_TARGET_NAME, null)
            ?: "Bluetooth earbuds"

        if (selectedAddress.isNullOrBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        try {
            val notification = buildOngoingNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                startForeground(ONGOING_NOTIFICATION_ID, notification, types)
            } else {
                startForeground(ONGOING_NOTIFICATION_ID, notification)
            }
        } catch (error: SecurityException) {
            Log.e(TAG, "Cannot start foreground monitor; check permissions", error)
            stopSelf(startId)
            return START_NOT_STICKY
        } catch (error: RuntimeException) {
            Log.e(TAG, "Could not start foreground monitor", error)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        prefs.edit().putBoolean(Prefs.KEY_MONITORING, true).apply()
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Deliberately keep the user-started foreground monitor alive if the activity is swiped away.
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            try {
                unregisterReceiver(bluetoothReceiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered by the system or a previous cleanup path.
            }
            receiverRegistered = false
        }
        Prefs.get(this).edit().putBoolean(Prefs.KEY_MONITORING, false).apply()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun bluetoothDeviceExtra(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    private fun captureLocationAndAlert(disconnectedAt: Long) {
        if (!hasLocationPermission()) {
            saveAndNotify(disconnectedAt, null)
            return
        }

        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val fallback = bestLastKnownLocation(locationManager)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            saveAndNotify(disconnectedAt, fallback)
            return
        }

        val provider = currentLocationProvider(locationManager)
        if (provider == null) {
            saveAndNotify(disconnectedAt, fallback)
            return
        }

        val resultHandled = AtomicBoolean(false)
        val cancellationSignal = CancellationSignal()
        val timeout = Runnable {
            if (resultHandled.compareAndSet(false, true)) {
                cancellationSignal.cancel()
                saveAndNotify(disconnectedAt, fallback)
            }
        }
        handler.postDelayed(timeout, LOCATION_TIMEOUT_MS)

        try {
            locationManager.getCurrentLocation(provider, cancellationSignal, mainExecutor) { location ->
                if (resultHandled.compareAndSet(false, true)) {
                    handler.removeCallbacks(timeout)
                    saveAndNotify(disconnectedAt, location ?: fallback)
                }
            }
        } catch (error: SecurityException) {
            handler.removeCallbacks(timeout)
            if (resultHandled.compareAndSet(false, true)) saveAndNotify(disconnectedAt, fallback)
        } catch (error: IllegalArgumentException) {
            handler.removeCallbacks(timeout)
            if (resultHandled.compareAndSet(false, true)) saveAndNotify(disconnectedAt, fallback)
        }
    }

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun bestLastKnownLocation(manager: LocationManager): Location? {
        if (!hasLocationPermission()) return null
        val candidates = mutableListOf<Location>()
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        for (provider in providers) {
            try {
                manager.getLastKnownLocation(provider)?.let(candidates::add)
            } catch (_: SecurityException) {
                // A permission may have been revoked while the watcher was running.
            } catch (_: IllegalArgumentException) {
                // Provider is not present on this phone.
            }
        }
        return candidates.maxByOrNull { it.time }
    }

    private fun currentLocationProvider(manager: LocationManager): String? {
        if (!hasLocationPermission()) return null
        // Prefer a fresh GPS fix, then a faster network-based fix where available.
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        return providers.firstOrNull { provider ->
            try {
                manager.isProviderEnabled(provider)
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun saveAndNotify(disconnectedAt: Long, location: Location?) {
        val editor = Prefs.get(this).edit()
            .putString(Prefs.KEY_LAST_DEVICE, selectedName)
            .putLong(Prefs.KEY_LAST_DISCONNECTED_AT, disconnectedAt)
            .putBoolean(Prefs.KEY_LAST_HAS_LOCATION, location != null)

        if (location != null) {
            editor.putString(Prefs.KEY_LAST_LATITUDE, location.latitude.toString())
                .putString(Prefs.KEY_LAST_LONGITUDE, location.longitude.toString())
                .putLong(Prefs.KEY_LAST_LOCATION_AT, location.time)
                .putFloat(Prefs.KEY_LAST_ACCURACY, location.accuracy)
        } else {
            editor.remove(Prefs.KEY_LAST_LATITUDE)
                .remove(Prefs.KEY_LAST_LONGITUDE)
                .remove(Prefs.KEY_LAST_LOCATION_AT)
                .remove(Prefs.KEY_LAST_ACCURACY)
        }
        editor.apply()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            manager.notify(ALERT_NOTIFICATION_ID, buildAlertNotification(location))
        } catch (error: SecurityException) {
            Log.w(TAG, "Notification permission is unavailable", error)
        }
        updateOngoingNotification()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val statusChannel = NotificationChannel(
            STATUS_CHANNEL_ID,
            "Monitoring status",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows that Earbud Guard is actively monitoring a paired device."
            setShowBadge(false)
        }
        val alertChannel = NotificationChannel(
            ALERT_CHANNEL_ID,
            "Earbud disconnect alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts when the selected Bluetooth earbuds disconnect."
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannel(statusChannel)
        manager.createNotificationChannel(alertChannel)
    }

    private fun buildOngoingNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            OPEN_APP_REQUEST_CODE,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, STATUS_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Earbud Guard is active")
            .setContentText("Watching $selectedName for a Bluetooth disconnect")
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .build()
    }

    private fun buildAlertNotification(location: Location?): Notification {
        val contentIntent = if (location != null) {
            val label = Uri.encode("$selectedName last phone location")
            val uri = Uri.parse("geo:${location.latitude},${location.longitude}?q=${location.latitude},${location.longitude}($label)")
            PendingIntent.getActivity(
                this,
                MAP_REQUEST_CODE,
                Intent(Intent.ACTION_VIEW, uri),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getActivity(
                this,
                OPEN_APP_REQUEST_CODE,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val text = if (location != null) {
            "Phone location saved. Tap to open it in a map."
        } else {
            "Bluetooth disconnected, but no phone location fix was available."
        }
        return Notification.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("$selectedName disconnected")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_EVENT)
            .build()
    }

    private fun updateOngoingNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            manager.notify(ONGOING_NOTIFICATION_ID, buildOngoingNotification())
        } catch (_: SecurityException) {
            // Foreground service remains active even if the user later disables notifications.
        }
    }

    companion object {
        private const val TAG = "EarbudGuard"
        private const val STATUS_CHANNEL_ID = "earbud_guard_status"
        private const val ALERT_CHANNEL_ID = "earbud_guard_alerts"
        private const val LE_AUDIO_CONNECTION_STATE_CHANGED = "android.bluetooth.action.LE_AUDIO_CONNECTION_STATE_CHANGED"
        private const val ONGOING_NOTIFICATION_ID = 4101
        private const val ALERT_NOTIFICATION_ID = 4102
        private const val OPEN_APP_REQUEST_CODE = 4103
        private const val MAP_REQUEST_CODE = 4104
        private const val DISCONNECT_DEBOUNCE_MS = 1_500L
        private const val LOCATION_TIMEOUT_MS = 12_000L
    }
}
