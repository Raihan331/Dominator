package com.peerless.remotecontrol

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val prefs = PrefsManager(context)
            // ফোন রিস্টার্ট নেয়ার পরও যদি Host হিসেবে পেয়ার করা থাকে তবে Sleep মোডে ব্যাকগ্রাউন্ড সার্ভিস চালু হবে
            if (prefs.isPaired && prefs.role == "HOST") {
                prefs.isHostingActive = true
                prefs.isHostAwake = false
                val serviceIntent = Intent(context, HostForegroundService::class.java)
                ContextCompat.startForegroundService(context, serviceIntent)
            }
        }
    }
}
