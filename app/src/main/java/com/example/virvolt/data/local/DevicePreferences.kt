package com.example.virvolt.data.local

import android.content.Context
import com.example.virvolt.ble.VirvoltClient

/**
 * Persistance locale des préférences vélo BLE et coefficients de calibration
 */
class DevicePreferences(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        // Migration unique : id=1 pos 15..18 (vrai ODO) est à l'échelle 0.01 km (10 m) comme le TRIP
        if (!prefs.getBoolean(KEY_ODO_SCALE_V2_MIGRATED, false)) {
            val currentOdoScale = prefs.getFloat(KEY_ODO_SCALE, 0.01f)
            if (kotlin.math.abs(currentOdoScale - 0.1f) < 0.001f) {
                prefs.edit().putFloat(KEY_ODO_SCALE, 0.01f).apply()
            }
            prefs.edit().putBoolean(KEY_ODO_SCALE_V2_MIGRATED, true).apply()
        }
    }

    var lastDeviceAddress: String
        get() = prefs.getString(KEY_DEVICE_ADDRESS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEVICE_ADDRESS, value.trim().uppercase()).apply()

    var lastDeviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, "VIRVOLT") ?: "VIRVOLT"
        set(value) = prefs.edit().putString(KEY_DEVICE_NAME, value).apply()

    var autoReconnect: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RECONNECT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_RECONNECT, value).apply()

    var odoScaleFactor: Float
        get() = prefs.getFloat(KEY_ODO_SCALE, 0.01f)
        set(value) = prefs.edit().putFloat(KEY_ODO_SCALE, value).apply()

    var tripScaleFactor: Float
        get() = prefs.getFloat(KEY_TRIP_SCALE, 0.01f)
        set(value) = prefs.edit().putFloat(KEY_TRIP_SCALE, value).apply()

    var headlightOffset: Int
        get() = prefs.getInt(KEY_HEADLIGHT_OFFSET, 57)
        set(value) = prefs.edit().putInt(KEY_HEADLIGHT_OFFSET, value).apply()

    var autoStartTrip: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START_TRIP, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START_TRIP, value).apply()

    var autoPauseTrip: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PAUSE_TRIP, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_PAUSE_TRIP, value).apply()

    var voiceGuidanceEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE_GUIDANCE, true)
        set(value) = prefs.edit().putBoolean(KEY_VOICE_GUIDANCE, value).apply()

    companion object {
        private const val PREFS_NAME = "virvolt_prefs"
        private const val KEY_DEVICE_ADDRESS = "last_device_address"
        private const val KEY_DEVICE_NAME = "last_device_name"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_ODO_SCALE = "odo_scale_factor"
        private const val KEY_TRIP_SCALE = "trip_scale_factor"
        private const val KEY_HEADLIGHT_OFFSET = "headlight_offset"
        private const val KEY_AUTO_START_TRIP = "auto_start_trip"
        private const val KEY_AUTO_PAUSE_TRIP = "auto_pause_trip"
        private const val KEY_VOICE_GUIDANCE = "voice_guidance_enabled"
        private const val KEY_ODO_SCALE_V2_MIGRATED = "odo_scale_v2_migrated"
    }
}
