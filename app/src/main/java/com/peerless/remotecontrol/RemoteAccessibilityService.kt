package com.peerless.remotecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.google.firebase.database.*
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

class RemoteAccessibilityService : AccessibilityService() {

    private lateinit var prefs: PrefsManager
    private var cmdRef: DatabaseReference? = null
    private var cmdListener: ValueEventListener? = null

    private val captureHandler = Handler(Looper.getMainLooper())
    private val captureExecutor = Executors.newSingleThreadExecutor()
    private var isLoopRunning = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = PrefsManager(this)
        startListeningCommands()
        startParentalScreenLoop()
    }

    private fun startListeningCommands() {
        val code = prefs.pairingCode
        if (code.isEmpty()) return

        cmdRef?.let { ref -> cmdListener?.let { ref.removeEventListener(it) } }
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

    // Parental Control Engine: Android 11+ / 14+ এ কালো স্ক্রিন ছাড়াই লাইভ স্ক্রিন ক্যাপচার
    private fun startParentalScreenLoop() {
        if (isLoopRunning) return
        isLoopRunning = true

        val runnable = object : Runnable {
            override fun run() {
                if (prefs.isPaired && prefs.role == "HOST" && prefs.isHostingActive && prefs.isHostAwake) {
                    if (cmdRef == null) startListeningCommands()
                    captureViaAccessibility()
                }
                // Android 11+ takeScreenshot() রেট-লিমিট (প্রতি ১.১ সেকেন্ডে স্মুথ ও নিরাপদ ফ্রেম)
                captureHandler.postDelayed(this, 1100L)
            }
        }
        captureHandler.post(runnable)
    }

    private fun captureViaAccessibility() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    captureExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            try {
                                val hardwareBuffer = screenshot.hardwareBuffer
                                val colorSpace = screenshot.colorSpace
                                val hwBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                                hardwareBuffer.close()

                                if (hwBitmap != null) {
                                    val softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                    hwBitmap.recycle()

                                    val targetW = 360
                                    val targetH = (360f * softBitmap.height / softBitmap.width).toInt()
                                    val scaled = Bitmap.createScaledBitmap(softBitmap, targetW, targetH, true)
                                    softBitmap.recycle()

                                    val out = ByteArrayOutputStream()
                                    scaled.compress(Bitmap.CompressFormat.JPEG, 50, out)
                                    scaled.recycle()

                                    val base64Frame = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                    val code = prefs.pairingCode
                                    if (code.isNotEmpty() && prefs.isHostAwake) {
                                        FirebaseDatabase.getInstance()
                                            .getReference("pairings/$code/screen")
                                            .setValue(base64Frame)
                                    }
                                }
                            } catch (_: Exception) {
                            }
                        }

                        override fun onFailure(errorCode: Int) {}
                    }
                )
            } catch (_: Exception) {
            }
        }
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

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // নতুন পেয়ারিং হলে লিসেনার রিফ্রেশ করা
        if (cmdRef == null && prefs.pairingCode.isNotEmpty()) {
            startListeningCommands()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        isLoopRunning = false
        captureHandler.removeCallbacksAndMessages(null)
        captureExecutor.shutdown()
        super.onDestroy()
    }
}
