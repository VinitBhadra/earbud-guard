package com.example.earbudguard

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var macInput: EditText
    private lateinit var statusTitle: TextView
    private lateinit var statusBody: TextView
    private lateinit var scanInfo: TextView
    private lateinit var startButton: Button
    private lateinit var lastEventText: TextView
    private lateinit var mapButton: Button
    private var pendingPermissionReturn = false

    private val ink = Color.rgb(32, 37, 50)
    private val muted = Color.rgb(102, 111, 128)
    private val page = Color.rgb(245, 246, 250)
    private val accent = Color.rgb(83, 79, 205)
    private val paleAccent = Color.rgb(235, 234, 255)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = page
        window.navigationBarColor = page
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.decorView.systemUiVisibility =
                window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }

        buildUi()
        macInput.setText(Prefs.get(this).getString(Prefs.KEY_TARGET_MAC, "") ?: "")
        refreshStatus()
        renderLastEvent()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        renderLastEvent()
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(24), dp(22), dp(34))
            setBackgroundColor(page)
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(scroll)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(text("Earbud Guard", 28f, ink, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(text("BLE", 12f, accent, bold = true).apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = rounded(paleAccent, dp(30).toFloat())
        })
        content.addView(header)
        content.addView(text(
            "Watch for your earbud’s BLE advertisement—pairing is not required.",
            15f,
            muted
        ).apply { setPadding(0, dp(8), 0, dp(22)) })

        val statusCard = card(content)
        statusTitle = text("Not monitoring", 19f, ink, bold = true)
        statusBody = text("Enter the earbud’s BLE MAC address and start the watcher.", 14f, muted)
        scanInfo = text("No BLE signal recorded yet.", 13f, muted)
        statusCard.addView(statusTitle)
        statusCard.addView(statusBody.apply { setPadding(0, dp(7), 0, 0) })
        statusCard.addView(scanInfo.apply { setPadding(0, dp(8), 0, 0) })

        val addressCard = card(content)
        addressCard.addView(text("BLE MAC address", 17f, ink, bold = true))
        macInput = EditText(this).apply {
            hint = "AA:BB:CC:DD:EE:FF"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            singleLine = true
            textSize = 17f
            setTextColor(ink)
            setHintTextColor(Color.rgb(145, 151, 165))
            setPadding(dp(13), dp(10), dp(13), dp(10))
            background = rounded(Color.rgb(247, 248, 252), dp(12).toFloat(), Color.rgb(225, 228, 236))
        }
        addressCard.addView(macInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)).apply {
            topMargin = dp(10)
        })
        addressCard.addView(text(
            "Use the stable address shown by a BLE scanner. The earbud must be advertising; a rotating/private MAC may not match.",
            13f,
            muted
        ).apply { setPadding(0, dp(8), 0, dp(12)) })

        startButton = button("Start BLE monitoring", accent, Color.WHITE)
        startButton.setOnClickListener { onStartOrStopClicked() }
        addressCard.addView(startButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))

        val eventCard = card(content)
        eventCard.addView(text("Last missing-device alert", 17f, ink, bold = true))
        lastEventText = text("No alert recorded yet.", 14f, muted).apply {
            setPadding(0, dp(9), 0, dp(8))
        }
        eventCard.addView(lastEventText)
        mapButton = button("Open phone’s last location in Maps", paleAccent, accent).apply {
            visibility = View.GONE
            setOnClickListener { openLastLocation() }
        }
        eventCard.addView(mapButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))

        val limitsCard = card(content)
        limitsCard.addView(text("How the 10-second alert works", 16f, ink, bold = true))
        limitsCard.addView(text(
            "The app keeps one MAC-filtered BLE scan active and checks for a signal. If it has not seen the address for 10 seconds, it saves the phone’s location and alerts once. When the signal returns, monitoring arms again. This is not GPS tracking of the earbuds; the phone location is only the point where the BLE signal was lost.",
            13f,
            muted
        ).apply { setPadding(0, dp(8), 0, 0) })
    }

    private fun onStartOrStopClicked() {
        if (isMonitorServiceRunning()) {
            stopService(Intent(this, MonitorService::class.java))
            statusTitle.text = "Stopping monitoring…"
            statusBody.text = "The BLE watcher is being stopped."
            startButton.text = "Start BLE monitoring"
            return
        }

        val mac = normalizeMac(macInput.text.toString())
        if (mac == null) {
            showToast("Enter a valid MAC like AA:BB:CC:DD:EE:FF.")
            return
        }

        val missing = permissionsToRequest()
        if (missing.isNotEmpty()) {
            pendingPermissionReturn = true
            requestPermissions(missing, REQUEST_PERMISSIONS)
            return
        }
        startMonitoringNow(mac)
    }

    private fun startMonitoringNow(mac: String) {
        pendingPermissionReturn = false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            showToast("This phone does not support Bluetooth Low Energy scanning.")
            return
        }

        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!locationManager.isLocationEnabled) {
            AlertDialog.Builder(this)
                .setTitle("Turn on Location")
                .setMessage("Location must be enabled so the app can save the phone’s position when the BLE signal disappears.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                .setNegativeButton("Not now", null)
                .show()
            return
        }

        val adapter = bluetoothAdapter()
        if (adapter == null) {
            showToast("This phone does not expose a Bluetooth adapter.")
            return
        }
        try {
            if (!adapter.isEnabled) {
                AlertDialog.Builder(this)
                    .setTitle("Turn on Bluetooth")
                    .setMessage("Bluetooth must be on to scan for the earbud’s BLE address.")
                    .setPositiveButton("Bluetooth settings") { _, _ ->
                        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
                return
            }
        } catch (_: SecurityException) {
            showToast("Allow Nearby devices access, then try again.")
            return
        }

        Prefs.get(this).edit().putString(Prefs.KEY_TARGET_MAC, mac).apply()
        val serviceIntent = Intent(this, MonitorService::class.java).apply {
            putExtra(MonitorContract.EXTRA_MAC, mac)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
            else startService(serviceIntent)
            statusTitle.text = "Starting BLE scan…"
            statusBody.text = "Watching $mac. Keep the ongoing notification visible."
            startButton.text = "Stop monitoring"
        } catch (error: Exception) {
            showToast("Could not start monitoring: ${error.localizedMessage ?: "check permissions"}")
        }
    }

    private fun permissionsToRequest(): Array<String> {
        val required = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                required += Manifest.permission.BLUETOOTH_SCAN
            }
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                required += Manifest.permission.BLUETOOTH_CONNECT
            }
        }
        if (!hasLocationPermission()) {
            required += Manifest.permission.ACCESS_COARSE_LOCATION
            required += Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            required += Manifest.permission.POST_NOTIFICATIONS
        }
        return required.distinct().toTypedArray()
    }

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS || !pendingPermissionReturn) return
        pendingPermissionReturn = false
        if (permissionsToRequest().isEmpty()) {
            showToast("Permissions granted. Tap Start BLE monitoring again.")
        } else {
            AlertDialog.Builder(this)
                .setTitle("Permissions needed")
                .setMessage("Nearby devices, precise Location, and notification access are needed for BLE monitoring and the last-location alert.")
                .setPositiveButton("App settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun bluetoothAdapter(): BluetoothAdapter? = try {
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    } catch (_: Exception) {
        null
    }

    private fun normalizeMac(value: String): String? {
        val normalized = value.trim().replace('-', ':').uppercase(Locale.ROOT)
        return if (MAC_PATTERN.matches(normalized)) normalized else null
    }

    private fun refreshStatus() {
        val prefs = Prefs.get(this)
        val running = isMonitorServiceRunning()
        val mac = prefs.getString(Prefs.KEY_TARGET_MAC, "") ?: ""
        if (!running) {
            statusTitle.text = "Not monitoring"
            statusBody.text = if (mac.isBlank()) {
                "Enter the earbud’s BLE MAC address and start the watcher."
            } else {
                "Last target: $mac. Enter another address or start the watcher."
            }
            startButton.text = "Start BLE monitoring"
        } else {
            when (prefs.getString(Prefs.KEY_MONITOR_STATUS, STATUS_WAITING)) {
                STATUS_FOUND -> {
                    statusTitle.text = "BLE device detected"
                    statusBody.text = "Watching $mac. An alert fires after 10 seconds without a signal."
                }
                STATUS_MISSING -> {
                    statusTitle.text = "BLE signal missing"
                    statusBody.text = "No signal from $mac for 10 seconds; the alert has been sent."
                }
                STATUS_SCAN_ERROR -> {
                    statusTitle.text = "BLE scan error"
                    statusBody.text = "The scanner stopped. Check Bluetooth and restart monitoring."
                }
                else -> {
                    statusTitle.text = "Waiting for BLE signal"
                    statusBody.text = "Watching $mac; waiting for the first advertisement."
                }
            }
            startButton.text = "Stop monitoring"
        }

        val lastSeen = prefs.getLong(Prefs.KEY_LAST_SEEN_AT, 0L)
        if (lastSeen > 0L) {
            val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(lastSeen))
            val rssi = prefs.getInt(Prefs.KEY_LAST_RSSI, 0)
            scanInfo.text = "Last BLE signal: $time  •  RSSI $rssi dBm"
        } else {
            scanInfo.text = "No BLE signal recorded yet."
        }
    }

    @Suppress("DEPRECATION")
    private fun isMonitorServiceRunning(): Boolean {
        val manager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return manager.getRunningServices(100).any { it.service.className == MonitorService::class.java.name }
    }

    private fun renderLastEvent() {
        val prefs = Prefs.get(this)
        val disconnectedAt = prefs.getLong(Prefs.KEY_LAST_DISCONNECTED_AT, 0L)
        val hasLocation = prefs.getBoolean(Prefs.KEY_LAST_HAS_LOCATION, false)
        if (disconnectedAt <= 0L) {
            lastEventText.text = "No alert recorded yet."
            mapButton.visibility = View.GONE
            return
        }

        val mac = prefs.getString(Prefs.KEY_LAST_MAC, "BLE device") ?: "BLE device"
        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(disconnectedAt))
        if (!hasLocation) {
            lastEventText.text = "$mac was not detected at $time. No phone location fix was available."
            mapButton.visibility = View.GONE
            return
        }

        val latitude = prefs.getString(Prefs.KEY_LAST_LATITUDE, null)?.toDoubleOrNull()
        val longitude = prefs.getString(Prefs.KEY_LAST_LONGITUDE, null)?.toDoubleOrNull()
        if (latitude == null || longitude == null) {
            lastEventText.text = "$mac was not detected at $time. Saved coordinates could not be read."
            mapButton.visibility = View.GONE
            return
        }

        val coordinates = String.format(Locale.getDefault(), "%.5f, %.5f", latitude, longitude)
        val locationAt = prefs.getLong(Prefs.KEY_LAST_LOCATION_AT, 0L)
        val accuracy = prefs.getFloat(Prefs.KEY_LAST_ACCURACY, 0f)
        val ageMs = if (locationAt > 0L) (disconnectedAt - locationAt).coerceAtLeast(0L) else 0L
        val staleNote = if (ageMs > 5 * 60 * 1000L) " This is a cached phone location." else ""
        val accuracyNote = if (accuracy > 0f) " (about ±${accuracy.toInt()} m)" else ""
        lastEventText.text = "$mac was not detected at $time.\nPhone location: $coordinates$accuracyNote.$staleNote"
        mapButton.visibility = View.VISIBLE
    }

    private fun openLastLocation() {
        val prefs = Prefs.get(this)
        if (!prefs.getBoolean(Prefs.KEY_LAST_HAS_LOCATION, false)) return
        val latitude = prefs.getString(Prefs.KEY_LAST_LATITUDE, null)?.toDoubleOrNull() ?: return
        val longitude = prefs.getString(Prefs.KEY_LAST_LONGITUDE, null)?.toDoubleOrNull() ?: return
        val label = Uri.encode("${prefs.getString(Prefs.KEY_LAST_MAC, "BLE device")} last phone location")
        val uri = Uri.parse("geo:$latitude,$longitude?q=$latitude,$longitude($label)")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            showToast("No maps app is available on this phone.")
        }
    }

    private fun card(parent: LinearLayout): LinearLayout {
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(17), dp(18), dp(17))
            background = rounded(Color.WHITE, dp(20).toFloat(), Color.rgb(230, 232, 239))
        }
        parent.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(15)
        })
        return view
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = true
        }

    private fun button(label: String, backgroundColor: Int, textColor: Int): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setTextColor(textColor)
            backgroundTintList = ColorStateList.valueOf(backgroundColor)
            minHeight = dp(48)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }

    private fun rounded(color: Int, radius: Float, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQUEST_PERMISSIONS = 502
        private const val MAC_PATTERN_STRING = "^(?:[0-9A-F]{2}:){5}[0-9A-F]{2}$"
        private val MAC_PATTERN = Regex(MAC_PATTERN_STRING)
        private const val STATUS_WAITING = "waiting"
        private const val STATUS_FOUND = "found"
        private const val STATUS_MISSING = "missing"
        private const val STATUS_SCAN_ERROR = "scan_error"
    }
}
