package com.example.earbudguard

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var deviceSpinner: Spinner
    private lateinit var statusTitle: TextView
    private lateinit var statusBody: TextView
    private lateinit var deviceHint: TextView
    private lateinit var startButton: Button
    private lateinit var lastEventText: TextView
    private lateinit var mapButton: Button

    private var pairedDevices: List<BluetoothDevice> = emptyList()
    private var pendingStartAfterPermission = false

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
        refreshDevices()
        updateMonitoringStatus()
        renderLastEvent()
    }

    override fun onResume() {
        super.onResume()
        refreshDevices()
        updateMonitoringStatus()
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
        val title = text("Earbud Guard", 28f, ink, bold = true)
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val badge = text("ANDROID MVP", 11f, accent, bold = true).apply {
            setPadding(dp(11), dp(7), dp(11), dp(7))
            background = rounded(paleAccent, dp(30).toFloat())
        }
        header.addView(badge)
        content.addView(header)

        content.addView(text(
            "Get an alert when your earbuds disconnect, with the phone’s last location.",
            15f,
            muted
        ).apply {
            setPadding(0, dp(8), 0, dp(22))
        })

        val statusCard = card(content)
        statusTitle = text("Not monitoring", 19f, ink, bold = true)
        statusBody = text("Choose your paired earbuds and start monitoring while they are connected.", 14f, muted)
        statusCard.addView(statusTitle)
        statusCard.addView(statusBody.apply { setPadding(0, dp(7), 0, 0) })

        val deviceCard = card(content)
        deviceCard.addView(text("Paired Bluetooth device", 17f, ink, bold = true))
        deviceSpinner = Spinner(this).apply {
            val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54))
            params.topMargin = dp(10)
            layoutParams = params
        }
        deviceCard.addView(deviceSpinner)
        deviceHint = text("Pair your earbuds in Android Bluetooth settings first.", 13f, muted).apply {
            setPadding(0, dp(5), 0, dp(10))
        }
        deviceCard.addView(deviceHint)

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val refreshButton = button("Refresh", paleAccent, accent)
        refreshButton.setOnClickListener { refreshDevices() }
        buttonRow.addView(refreshButton, LinearLayout.LayoutParams(0, dp(50), 1f).apply { rightMargin = dp(8) })

        startButton = button("Start monitoring", accent, Color.WHITE)
        startButton.setOnClickListener { onStartOrStopClicked() }
        buttonRow.addView(startButton, LinearLayout.LayoutParams(0, dp(50), 1.45f).apply { leftMargin = dp(8) })
        deviceCard.addView(buttonRow)

        val eventCard = card(content)
        eventCard.addView(text("Latest disconnect", 17f, ink, bold = true))
        lastEventText = text("No disconnect captured yet.", 14f, muted).apply {
            setPadding(0, dp(9), 0, dp(8))
        }
        eventCard.addView(lastEventText)
        mapButton = button("Open last location in Maps", paleAccent, accent).apply {
            visibility = View.GONE
            setOnClickListener { openLastLocation() }
        }
        eventCard.addView(mapButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))

        val limitsCard = card(content)
        limitsCard.addView(text("A quick note", 16f, ink, bold = true))
        limitsCard.addView(text(
            "This saves the phone’s location when Bluetooth disconnects—it does not GPS-track the earbuds after they are out of range. A disconnect can also mean the buds were switched off or the link briefly dropped. Keep Bluetooth, Location, and notifications on; Android shows an ongoing notification while monitoring.",
            13f,
            muted
        ).apply { setPadding(0, dp(8), 0, 0) })
    }

    private fun onStartOrStopClicked() {
        if (isMonitorServiceRunning()) {
            stopService(Intent(this, MonitorService::class.java))
            statusTitle.text = "Stopping monitoring…"
            statusBody.text = "The background watcher is being stopped."
            startButton.text = "Start monitoring"
            return
        }

        val missing = permissionsToRequest()
        if (missing.isNotEmpty()) {
            pendingStartAfterPermission = true
            requestPermissions(missing, REQUEST_PERMISSIONS)
            return
        }
        startMonitoringNow()
    }

    private fun startMonitoringNow() {
        pendingStartAfterPermission = false

        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!locationManager.isLocationEnabled) {
            AlertDialog.Builder(this)
                .setTitle("Turn on Location")
                .setMessage("Location must be enabled so the app can save the phone’s location when the earbuds disconnect.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                .setNegativeButton("Not now", null)
                .show()
            return
        }

        val bluetoothAdapter = getBluetoothAdapter()
        if (bluetoothAdapter == null) {
            showToast("This phone does not expose a Bluetooth adapter.")
            return
        }
        if (!bluetoothAdapter.isEnabled) {
            AlertDialog.Builder(this)
                .setTitle("Turn on Bluetooth")
                .setMessage("Bluetooth needs to be on to notice when the selected earbuds disconnect.")
                .setPositiveButton("Bluetooth settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        val index = deviceSpinner.selectedItemPosition - 1 // Row 0 is the explicit "choose" prompt.
        val device = pairedDevices.getOrNull(index)
        if (device == null) {
            showToast("Select your earbuds from the list first.")
            return
        }

        val address: String
        val name: String
        try {
            address = device.address
            name = device.name?.takeIf { it.isNotBlank() } ?: "Bluetooth earbuds"
        } catch (_: SecurityException) {
            showToast("Allow Nearby devices access, then try again.")
            return
        }

        Prefs.get(this).edit()
            .putString(Prefs.KEY_TARGET_ADDRESS, address)
            .putString(Prefs.KEY_TARGET_NAME, name)
            .apply()

        val serviceIntent = Intent(this, MonitorService::class.java).apply {
            putExtra(MonitorContract.EXTRA_ADDRESS, address)
            putExtra(MonitorContract.EXTRA_NAME, name)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            statusTitle.text = "Starting monitoring…"
            statusBody.text = "Keep the earbuds connected while the watcher arms."
            startButton.text = "Stop monitoring"
        } catch (error: Exception) {
            showToast("Could not start monitoring: ${error.localizedMessage ?: "check permissions"}")
        }
    }

    private fun permissionsToRequest(): Array<String> {
        val required = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothConnectPermission()) {
            required += Manifest.permission.BLUETOOTH_CONNECT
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

    private fun hasBluetoothConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS) return

        refreshDevices()
        if (pendingStartAfterPermission) {
            pendingStartAfterPermission = false
            if (permissionsToRequest().isEmpty()) {
                showToast("Permissions granted. Select your earbuds, then tap Start monitoring.")
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Permissions needed")
                    .setMessage("Earbud Guard needs Nearby devices, Location, and notification access for this feature. You can enable them in app settings.")
                    .setPositiveButton("App settings") { _, _ ->
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun refreshDevices() {
        if (!hasBluetoothConnectPermission()) {
            pairedDevices = emptyList()
            setDeviceChoices(listOf("Grant Nearby devices permission to list paired devices"))
            deviceHint.text = "Tap Start monitoring to grant the permission."
            return
        }

        val adapter = getBluetoothAdapter()
        if (adapter == null) {
            pairedDevices = emptyList()
            setDeviceChoices(listOf("Bluetooth is not available"))
            deviceHint.text = "This Android device has no Bluetooth adapter."
            return
        }
        if (!adapter.isEnabled) {
            pairedDevices = emptyList()
            setDeviceChoices(listOf("Bluetooth is turned off"))
            deviceHint.text = "Turn Bluetooth on, then tap Refresh."
            return
        }

        pairedDevices = try {
            adapter.bondedDevices
                .toList()
                .sortedBy { safeDeviceName(it).lowercase(Locale.getDefault()) }
        } catch (_: SecurityException) {
            emptyList()
        }

        if (pairedDevices.isEmpty()) {
            setDeviceChoices(listOf("No paired devices found"))
            deviceHint.text = "Pair the earbuds in Android Settings → Bluetooth, then tap Refresh."
            return
        }

        val labels = mutableListOf("Choose your earbuds…")
        labels += pairedDevices.map { device ->
            val name = safeDeviceName(device)
            val suffix = try { device.address.takeLast(5) } catch (_: SecurityException) { "" }
            if (suffix.isBlank()) name else "$name  ··$suffix"
        }
        setDeviceChoices(labels)
        deviceHint.text = "Select the earbuds, then start while they are connected."

        val savedAddress = Prefs.get(this).getString(Prefs.KEY_TARGET_ADDRESS, null)
        val savedIndex = pairedDevices.indexOfFirst { device ->
            try { device.address == savedAddress } catch (_: SecurityException) { false }
        }
        if (savedIndex >= 0) deviceSpinner.setSelection(savedIndex + 1) else deviceSpinner.setSelection(0)
    }

    private fun setDeviceChoices(labels: List<String>) {
        val spinnerAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        deviceSpinner.adapter = spinnerAdapter
    }

    private fun safeDeviceName(device: BluetoothDevice): String = try {
        device.name?.takeIf { it.isNotBlank() } ?: "Bluetooth device"
    } catch (_: SecurityException) {
        "Bluetooth device"
    }

    private fun getBluetoothAdapter(): BluetoothAdapter? = try {
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    } catch (_: Exception) {
        null
    }

    private fun updateMonitoringStatus() {
        val running = isMonitorServiceRunning()
        val savedName = Prefs.get(this).getString(Prefs.KEY_TARGET_NAME, "your earbuds") ?: "your earbuds"
        if (running) {
            statusTitle.text = "Monitoring"
            statusBody.text = "Watching $savedName. The ongoing notification means the monitor is active."
            startButton.text = "Stop monitoring"
        } else {
            statusTitle.text = "Not monitoring"
            statusBody.text = "Choose your paired earbuds and start monitoring while they are connected."
            startButton.text = "Start monitoring"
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
            lastEventText.text = "No disconnect captured yet."
            mapButton.visibility = View.GONE
            return
        }

        val name = prefs.getString(Prefs.KEY_LAST_DEVICE, "Earbuds") ?: "Earbuds"
        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(disconnectedAt))
        if (!hasLocation) {
            lastEventText.text = "$name disconnected at $time.\nNo phone location fix was available."
            mapButton.visibility = View.GONE
            return
        }

        val latitude = prefs.getString(Prefs.KEY_LAST_LATITUDE, null)?.toDoubleOrNull()
        val longitude = prefs.getString(Prefs.KEY_LAST_LONGITUDE, null)?.toDoubleOrNull()
        if (latitude == null || longitude == null) {
            lastEventText.text = "$name disconnected at $time.\nSaved coordinates could not be read."
            mapButton.visibility = View.GONE
            return
        }

        val coordinates = String.format(Locale.getDefault(), "%.5f, %.5f", latitude, longitude)
        val locationAt = prefs.getLong(Prefs.KEY_LAST_LOCATION_AT, 0L)
        val accuracy = prefs.getFloat(Prefs.KEY_LAST_ACCURACY, 0f)
        val ageMs = if (locationAt > 0L) (disconnectedAt - locationAt).coerceAtLeast(0L) else 0L
        val staleNote = if (ageMs > 5 * 60 * 1000L) "\nNote: this is a cached phone location." else ""
        val accuracyNote = if (accuracy > 0f) " (about ±${accuracy.toInt()} m)" else ""
        lastEventText.text = "$name disconnected at $time.\nPhone location: $coordinates$accuracyNote.$staleNote"
        mapButton.visibility = View.VISIBLE
    }

    private fun openLastLocation() {
        val prefs = Prefs.get(this)
        if (!prefs.getBoolean(Prefs.KEY_LAST_HAS_LOCATION, false)) return
        val latitude = prefs.getString(Prefs.KEY_LAST_LATITUDE, null)?.toDoubleOrNull() ?: return
        val longitude = prefs.getString(Prefs.KEY_LAST_LONGITUDE, null)?.toDoubleOrNull() ?: return
        val label = Uri.encode("${prefs.getString(Prefs.KEY_LAST_DEVICE, "Earbuds")} last phone location")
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
        private const val REQUEST_PERMISSIONS = 501
    }
}
