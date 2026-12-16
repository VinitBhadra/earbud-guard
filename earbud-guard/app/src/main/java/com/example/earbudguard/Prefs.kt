package com.example.earbudguard

import android.content.Context

internal object Prefs {
    private const val FILE = "earbud_guard_settings"

    const val KEY_TARGET_MAC = "target_mac"
    const val KEY_MONITORING = "monitoring"
    const val KEY_MONITOR_STATUS = "monitor_status"

    const val KEY_LAST_MAC = "last_mac"
    const val KEY_LAST_SEEN_AT = "last_seen_at"
    const val KEY_LAST_RSSI = "last_rssi"
    const val KEY_LAST_DISCONNECTED_AT = "last_disconnected_at"
    const val KEY_LAST_HAS_LOCATION = "last_has_location"
    const val KEY_LAST_LATITUDE = "last_latitude"
    const val KEY_LAST_LONGITUDE = "last_longitude"
    const val KEY_LAST_LOCATION_AT = "last_location_at"
    const val KEY_LAST_ACCURACY = "last_accuracy"

    fun get(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}

internal object MonitorContract {
    const val EXTRA_MAC = "com.example.earbudguard.EXTRA_MAC"
}
