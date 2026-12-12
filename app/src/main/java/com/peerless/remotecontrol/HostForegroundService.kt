package com.peerless.remotecontrol

import android.app.*
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.google.firebase.database.*

class HostForegroundService : Service() {

    private lateinit var prefs: PrefsManager
    private var controlListener: ValueEventListener? = null
    private var controlRef: DatabaseReference? = null

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateNotification("PEERLESS Remote (Sleep Mode)", "Battery saver active. Waiting for controller...")
        listenForControllerState()
        return START_STICKY
    }

    private fun listenForControllerState() {
        val code = prefs.pairingCode
        if (code.isEmpty()) return

        controlListener?.let { controlRef?.removeEventListener(it) }

        controlRef = FirebaseDatabase.getInstance().getReference("pairings/$code/controlling")
        controlListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (!prefs.isPaired || !prefs.isHostingActive) return

                val isControllerActive = snapshot.getValue(Boolean::class.java) ?: false

                if (isControllerActive) {
                    // Controller সক্রিয় -> Active Mode
                    prefs.isHostAwake = true
                    updateNotification("PEERLESS Remote (Active)", "Controller is connected & controlling")
                } else {
                    // Controller নিষ্ক্রিয় -> Sleep Mode (ব্যাটারি সাশ্রয়ী)
                    prefs.isHostAwake = false
                    updateNotification("PEERLESS Remote (Sleep Mode)", "Battery saver active. Waiting for controller...")
                }
            }

            override fun onCancelled(error: DatabaseError) {}
        }
        controlRef?.addValueEventListener(controlListener!!)
    }

    private fun updateNotification(title: String, text: String) {
        val notification = NotificationCompat.Builder(this, "HOST_CHANNEL")
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        startForeground(101, notification)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "HOST_CHANNEL",
                "Remote Hosting Service",
                NotificationManager.IMPORTANCE_MIN
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        controlListener?.let { controlRef?.removeEventListener(it) }
        prefs.isHostAwake = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
