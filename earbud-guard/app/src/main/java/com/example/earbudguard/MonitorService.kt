package com.example.earbudguard

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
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
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/** Monitors one user-entered BLE MAC without pairing or opening a GATT connection. */
class MonitorService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var targetMac: String = ""
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var scanRunning = false
    private var alertSent = false
    private var hasSeenTarget = false
    private var scanStartedElapsed = 0L
    private var lastSeenElapsed = 0L
    private var lastSeenWallClock = 0L
    private var lastRssi = 0
    private var lastSeenPersistElapsed = 0L

    private val presenceWatchdog = object : Runnable {
        override fun run() {
            if (!scanRunning) return
            val now = SystemClock.elapsedRealtime()
            val baseline = if (lastSeenElapsed > 0L) lastSeenElapsed else scanStartedElapsed
            if (!alertSent && now - baseline >= MISSING_TIMEOUT_MS) {
                alertSent = true
                setMonitorStatus(STATUS_MISSING)
                captureLocationAndAlert(System.currentTimeMillis())
            }
            handler.postDelayed(this, WATCHDOG_TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = Prefs.get(this)
        targetMac = intent?.getStringExtra(MonitorContract.EXTRA_MAC)
            ?: prefs.getString(Prefs.KEY_TARGET_MAC, "")
            ?: ""
        targetMac = targetMac.trim().uppercase()
        if (!MAC_PATTERN.matches(targetMac)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        alertSent = false
        hasSeenTarget = false
        scanStartedElapsed = SystemClock.elapsedRealtime()
        lastSeenElapsed = 0L
        lastSeenWallClock = 0L
        lastRssi = 0
        lastSeenPersistElapsed = 0L
        prefs.edit()
            .putString(Prefs.KEY_TARGET_MAC, targetMac)
            .putBoolean(Prefs.KEY_MONITORING, true)
            .putString(Prefs.KEY_MONITOR_STATUS, STATUS_WAITING)
            .putLong(Prefs.KEY_LAST_SEEN_AT, 0L)
            .putInt(Prefs.KEY_LAST_RSSI, 0)
            .apply()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                startForeground(ONGOING_NOTIFICATION_ID, buildOngoingNotification(), types)
            } else {
                startForeground(ONGOING_NOTIFICATION_ID, buildOngoingNotification())
            }
        } catch (error: SecurityException) {
            Log.e(TAG, "Cannot start monitor foreground service", error)
            failMonitoring("Required permissions were not granted.")
            return START_NOT_STICKY
        } catch (error: RuntimeException) {
            Log.e(TAG, "Could not start monitor foreground service", error)
            failMonitoring("Android could not start the foreground monitor.")
            return START_NOT_STICKY
        }

        startFilteredBleScan()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep the user-started foreground scan alive when the activity is swiped away.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(presenceWatchdog)
        stopBleScan()
        Prefs.get(this).edit().putBoolean(Prefs.KEY_MONITORING, false).apply()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }

    private fun startFilteredBleScan() {
        val adapter = try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        } catch (error: Exception) {
            failMonitoring("Could not access the Bluetooth adapter.")
            return
        }

        if (adapter == null) {
            failMonitoring("This phone has no Bluetooth adapter.")
            return
        }
        try {
            if (!adapter.isEnabled) {
                failMonitoring("Bluetooth is turned off. Turn it on and start monitoring again.")
                return
            }
        } catch (error: SecurityException) {
            failMonitoring("Allow Nearby devices access, then start monitoring again.")
            return
        }

        val bleScanner = try {
            adapter.bluetoothLeScanner
        } catch (error: SecurityException) {
            failMonitoring("Bluetooth scan permission is missing.")
            return
        }
        if (bleScanner == null) {
            failMonitoring("The BLE scanner is unavailable. Check that Bluetooth is on.")
            return
        }

        val filter = try {
            ScanFilter.Builder().setDeviceAddress(targetMac).build()
        } catch (error: IllegalArgumentException) {
            failMonitoring("The MAC address is not a valid BLE address.")
            return
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                markTargetSeen(result.rssi)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                if (results.isNotEmpty()) markTargetSeen(results.last().rssi)
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    failMonitoring("Android BLE scan failed (code $errorCode). Check the MAC and Bluetooth, then retry.")
                }
            }
        }

        scanner = bleScanner
        scanCallback = callback
        scanStartedElapsed = SystemClock.elapsedRealtime()
        scanRunning = true
        try {
            // Start one filtered scan. The watchdog applies the 10-second no-signal timeout;
            // repeatedly starting/stopping scans can be throttled by Android.
            bleScanner.startScan(listOf(filter), settings, callback)
            handler.removeCallbacks(presenceWatchdog)
            handler.postDelayed(presenceWatchdog, WATCHDOG_TICK_MS)
            updateOngoingNotification()
        } catch (error: SecurityException) {
            failMonitoring("Bluetooth scan permission is missing.")
        } catch (error: IllegalArgumentException) {
            failMonitoring("Android rejected the MAC-address scan filter.")
        } catch (error: RuntimeException) {
            failMonitoring("Could not start the BLE scan: ${error.localizedMessage ?: "unknown error"}")
        }
    }

    private fun markTargetSeen(rssi: Int) {
        if (!scanRunning) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val wasMissing = alertSent
        val firstSignal = !hasSeenTarget
        hasSeenTarget = true
        alertSent = false
        lastSeenElapsed = nowElapsed
        lastSeenWallClock = System.currentTimeMillis()
        lastRssi = rssi

        if (firstSignal || wasMissing || nowElapsed - lastSeenPersistElapsed >= LAST_SEEN_PERSIST_MS) {
            lastSeenPersistElapsed = nowElapsed
            Prefs.get(this).edit()
                .putLong(Prefs.KEY_LAST_SEEN_AT, lastSeenWallClock)
                .putInt(Prefs.KEY_LAST_RSSI, lastRssi)
                .apply()
        }
        if (firstSignal || wasMissing) {
            setMonitorStatus(STATUS_FOUND)
            updateOngoingNotification()
            if (wasMissing) postRecoveryNotification()
        }
    }

    private fun setMonitorStatus(value: String) {
        Prefs.get(this).edit().putString(Prefs.KEY_MONITOR_STATUS, value).apply()
        updateOngoingNotification()
    }

    private fun failMonitoring(message: String) {
        if (!scanRunning && Prefs.get(this).getBoolean(Prefs.KEY_MONITORING, false).not()) return
        scanRunning = false
        handler.removeCallbacks(presenceWatchdog)
        stopBleScan()
        Prefs.get(this).edit()
            .putBoolean(Prefs.KEY_MONITORING, false)
            .putString(Prefs.KEY_MONITOR_STATUS, STATUS_SCAN_ERROR)
            .apply()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            manager.notify(SCAN_ERROR_NOTIFICATION_ID, buildMessageNotification("BLE scan stopped", message))
        } catch (_: SecurityException) {
            // The app UI also displays the stopped/error state.
        }
        stopSelf()
    }

    private fun stopBleScan() {
        val currentScanner = scanner
        val currentCallback = scanCallback
        if (currentScanner != null && currentCallback != null) {
            try {
                currentScanner.stopScan(currentCallback)
            } catch (_: SecurityException) {
                // Bluetooth permission may have been revoked while monitoring.
            } catch (_: RuntimeException) {
                // Scanner may already have stopped because Bluetooth was disabled.
            }
        }
        scanRunning = false
        scanner = null
        scanCallback = null
    }

    private fun captureLocationAndAlert(alertAt: Long) {
        if (!hasLocationPermission()) {
            saveAndPostMissingAlert(alertAt, null)
            return
        }

        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val fallback = bestLastKnownLocation(locationManager)
        // Alert at the 10-second threshold immediately. A fresh GPS fix may take longer;
        // if one arrives, update the same notification and saved event without alerting twice.
        saveAndPostMissingAlert(alertAt, fallback)

        val provider = currentLocationProvider(locationManager) ?: return
        val resultHandled = AtomicBoolean(false)
        val cancellationSignal = CancellationSignal()
        val timeout = Runnable {
            if (resultHandled.compareAndSet(false, true)) cancellationSignal.cancel()
        }
        handler.postDelayed(timeout, LOCATION_TIMEOUT_MS)
        try {
            locationManager.getCurrentLocation(provider, cancellationSignal, mainExecutor) { location ->
                if (resultHandled.compareAndSet(false, true)) {
                    handler.removeCallbacks(timeout)
                    if (location != null) saveAndPostMissingAlert(alertAt, location)
                }
            }
        } catch (_: SecurityException) {
            handler.removeCallbacks(timeout)
            resultHandled.compareAndSet(false, true)
        } catch (_: IllegalArgumentException) {
            handler.removeCallbacks(timeout)
            resultHandled.compareAndSet(false, true)
        }
    }

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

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
                // Location permission may have been revoked.
            } catch (_: IllegalArgumentException) {
                // Provider is not present on this phone.
            }
        }
        return candidates.maxByOrNull { it.time }
    }

    private fun currentLocationProvider(manager: LocationManager): String? {
        if (!hasLocationPermission()) return null
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        return providers.firstOrNull { provider ->
            try {
                manager.isProviderEnabled(provider)
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun saveAndPostMissingAlert(alertAt: Long, location: Location?) {
        val prefs = Prefs.get(this)
        val editor = prefs.edit()
            .putString(Prefs.KEY_LAST_MAC, targetMac)
            .putLong(Prefs.KEY_LAST_DISCONNECTED_AT, alertAt)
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
            val body = if (location != null) {
                "No BLE signal from $targetMac for 10 seconds. Tap to open the phone’s last location."
            } else {
                "No BLE signal from $targetMac for 10 seconds. No phone location fix was available."
            }
            manager.notify(MISSING_NOTIFICATION_ID, buildMessageNotification("BLE device not detected", body, location))
        } catch (error: SecurityException) {
            Log.w(TAG, "Notification permission is unavailable", error)
        }
        updateOngoingNotification()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(STATUS_CHANNEL_ID, "BLE monitoring status", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows that Earbud Guard is actively scanning for the entered BLE MAC."
                setShowBadge(false)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(ALERT_CHANNEL_ID, "BLE lost-device alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Alerts when the selected BLE address has not been seen for 10 seconds."
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
        )
    }

    private fun buildOngoingNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            OPEN_APP_REQUEST_CODE,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val state = when (Prefs.get(this).getString(Prefs.KEY_MONITOR_STATUS, STATUS_WAITING)) {
            STATUS_FOUND -> "BLE signal detected"
            STATUS_MISSING -> "No BLE signal for 10 seconds"
            else -> "Waiting for BLE signal"
        }
        return Notification.Builder(this, STATUS_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Earbud Guard is scanning")
            .setContentText("$state · $targetMac")
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .build()
    }

    private fun buildMessageNotification(title: String, body: String, location: Location? = null): Notification {
        val contentIntent = if (location != null) {
            val label = Uri.encode("$targetMac last phone location")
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
        return Notification.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_EVENT)
            .build()
    }

    private fun postRecoveryNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            manager.notify(
                RECOVERY_NOTIFICATION_ID,
                buildMessageNotification("BLE device detected again", "The address $targetMac is being seen again.")
            )
        } catch (_: SecurityException) {
            // The ongoing service still reflects the recovered state.
        }
    }

    private fun updateOngoingNotification() {
        if (!scanRunning) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            manager.notify(ONGOING_NOTIFICATION_ID, buildOngoingNotification())
        } catch (_: SecurityException) {
            // The foreground service remains active if notifications are later disabled.
        }
    }

    companion object {
        private const val TAG = "EarbudGuard"
        private const val STATUS_CHANNEL_ID = "earbud_guard_status"
        private const val ALERT_CHANNEL_ID = "earbud_guard_alerts"
        private const val ONGOING_NOTIFICATION_ID = 5101
        private const val MISSING_NOTIFICATION_ID = 5102
        private const val SCAN_ERROR_NOTIFICATION_ID = 5103
        private const val RECOVERY_NOTIFICATION_ID = 5104
        private const val OPEN_APP_REQUEST_CODE = 5105
        private const val MAP_REQUEST_CODE = 5106
        private const val MISSING_TIMEOUT_MS = 10_000L
        private const val WATCHDOG_TICK_MS = 1_000L
        private const val LAST_SEEN_PERSIST_MS = 5_000L
        private const val LOCATION_TIMEOUT_MS = 12_000L
        private val MAC_PATTERN = Regex("^(?:[0-9A-F]{2}:){5}[0-9A-F]{2}$")
        private const val STATUS_WAITING = "waiting"
        private const val STATUS_FOUND = "found"
        private const val STATUS_MISSING = "missing"
        private const val STATUS_SCAN_ERROR = "scan_error"
    }
}
