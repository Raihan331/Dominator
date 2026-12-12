package com.peerless.remotecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import com.google.firebase.database.*

class RemoteAccessibilityService : AccessibilityService() {

    private lateinit var prefs: PrefsManager
    private var cmdRef: DatabaseReference? = null
    private var cmdListener: ValueEventListener? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = PrefsManager(this)
        startListening()
    }

    private fun startListening() {
        val code = prefs.pairingCode
        if (code.isEmpty()) return

        cmdRef = FirebaseDatabase.getInstance().getReference("pairings/$code")
        cmdListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                // Sleep মোডে থাকলে (isHostAwake == false) কোনো কাজ করবে না যাতে ব্যাটারি না ফুরায়
                if (!prefs.isPaired || prefs.role != "HOST" || !prefs.isHostingActive || !prefs.isHostAwake) {
                    return
                }

                val cmd = snapshot.child("cmd").getValue(String::class.java) ?: "NONE"
                when (cmd) {
                    "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
                    "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
                    "TAP_CENTER" -> performTap(540f, 1200f)
                }

                if (cmd != "NONE") {
                    cmdRef?.child("cmd")?.setValue("NONE")
                }
            }

            override fun onCancelled(error: DatabaseError) {}
        }
        cmdRef?.addValueEventListener(cmdListener!!)
    }

    private fun performTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        dispatchGesture(gesture, null, null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
