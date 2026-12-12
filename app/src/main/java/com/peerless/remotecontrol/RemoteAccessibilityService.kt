package com.peerless.remotecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.util.DisplayMetrics
import android.view.WindowManager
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

        cmdRef = FirebaseDatabase.getInstance().getReference("pairings/$code/action")
        cmdListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (!prefs.isPaired || prefs.role != "HOST" || !prefs.isHostingActive || !prefs.isHostAwake) {
                    return
                }

                val type = snapshot.child("type").getValue(String::class.java) ?: return
                if (type == "NONE") return

                val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(metrics)
                val screenW = metrics.widthPixels.toFloat()
                val screenH = metrics.heightPixels.toFloat()

                when (type) {
                    "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
                    "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
                    "RECENTS" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                    "TAP" -> {
                        val xPct = snapshot.child("x1").getValue(Double::class.java)?.toFloat() ?: 0.5f
                        val yPct = snapshot.child("y1").getValue(Double::class.java)?.toFloat() ?: 0.5f
                        performGestureStroke(xPct * screenW, yPct * screenH, xPct * screenW, yPct * screenH, 60L)
                    }
                    "SWIPE" -> {
                        val x1 = (snapshot.child("x1").getValue(Double::class.java)?.toFloat() ?: 0.5f) * screenW
                        val y1 = (snapshot.child("y1").getValue(Double::class.java)?.toFloat() ?: 0.5f) * screenH
                        val x2 = (snapshot.child("x2").getValue(Double::class.java)?.toFloat() ?: 0.5f) * screenW
                        val y2 = (snapshot.child("y2").getValue(Double::class.java)?.toFloat() ?: 0.5f) * screenH
                        performGestureStroke(x1, y1, x2, y2, 300L)
                    }
                }

                cmdRef?.child("type")?.setValue("NONE")
            }

            override fun onCancelled(error: DatabaseError) {}
        }
        cmdRef?.addValueEventListener(cmdListener!!)
    }

    private fun performGestureStroke(startX: Float, startY: Float, endX: Float, endY: Float, duration: Long) {
        val path = Path().apply {
            moveTo(startX, startY)
            if (startX != endX || startY != endY) {
                lineTo(endX, endY)
            }
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        dispatchGesture(gesture, null, null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
