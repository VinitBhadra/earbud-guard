package com.example.earbudguard

import android.content.Context

internal object Prefs {
    private const val FILE = "earbud_guard_settings"

    const val KEY_TARGET_ADDRESS = "target_address"
    const val KEY_TARGET_NAME = "target_name"
    const val KEY_MONITORING = "monitoring"

    const val KEY_LAST_DEVICE = "last_device"
    const val KEY_LAST_DISCONNECTED_AT = "last_disconnected_at"
    const val KEY_LAST_HAS_LOCATION = "last_has_location"
    const val KEY_LAST_LATITUDE = "last_latitude"
    const val KEY_LAST_LONGITUDE = "last_longitude"
    const val KEY_LAST_LOCATION_AT = "last_location_at"
    const val KEY_LAST_ACCURACY = "last_accuracy"

    fun get(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}

internal object MonitorContract {
    const val EXTRA_ADDRESS = "com.example.earbudguard.EXTRA_ADDRESS"
    const val EXTRA_NAME = "com.example.earbudguard.EXTRA_NAME"
}
