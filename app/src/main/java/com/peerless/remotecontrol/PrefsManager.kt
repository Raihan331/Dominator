package com.peerless.remotecontrol

import android.content.Context

class PrefsManager(context: Context) {
    private val prefs = context.getSharedPreferences("peerless_remote_prefs", Context.MODE_PRIVATE)

    var isPaired: Boolean
        get() = prefs.getBoolean("is_paired", false)
        set(value) = prefs.edit().putBoolean("is_paired", value).apply()

    var role: String // "HOST", "CONTROLLER", or ""
        get() = prefs.getString("role", "") ?: ""
        set(value) = prefs.edit().putString("role", value).apply()

    var pairingCode: String
        get() = prefs.getString("pairing_code", "") ?: ""
        set(value) = prefs.edit().putString("pairing_code", value).apply()

    var isHostingActive: Boolean
        get() = prefs.getBoolean("is_hosting_active", false)
        set(value) = prefs.edit().putBoolean("is_hosting_active", value).apply()

    var isHostAwake: Boolean
        get() = prefs.getBoolean("is_host_awake", false)
        set(value) = prefs.edit().putBoolean("is_host_awake", value).apply()

    fun unpairAll() {
        prefs.edit().clear().apply()
    }
}
