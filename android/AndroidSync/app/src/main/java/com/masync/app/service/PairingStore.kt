package com.masync.app.service

import android.content.Context
import android.content.SharedPreferences
import android.util.Log

/**
 * Persists the last-known Mac host and paired deviceId so we can auto-reconnect
 * on subsequent launches without requiring the user to manually type the IP or PIN.
 */
object PairingStore {
    private const val TAG = "masync"
    private const val PREFS = "masync_pairing"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    var pairedMacHost: String?
        get() = prefs.getString("mac_host", null)
        set(value) { prefs.edit().putString("mac_host", value).apply(); Log.i(TAG, "stored mac_host=$value") }

    var pairedMacPort: Int
        get() = prefs.getInt("mac_port", 47191)
        set(value) { prefs.edit().putInt("mac_port", value).apply() }

    var pairedMacDeviceId: String?
        get() = prefs.getString("mac_device_id", null)
        set(value) { prefs.edit().putString("mac_device_id", value).apply(); Log.i(TAG, "stored mac_device_id=$value") }

    var isPaired: Boolean
        get() = prefs.getBoolean("is_paired", false)
        set(value) { prefs.edit().putBoolean("is_paired", value).apply() }

    fun clear() {
        prefs.edit().clear().apply()
    }
}