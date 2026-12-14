package com.peerless.remotecontrol

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.google.firebase.database.*
import java.io.ByteArrayOutputStream

class HostForegroundService : Service() {

    private lateinit var prefs: PrefsManager
    private var controlListener: ValueEventListener? = null
    private var controlRef: DatabaseReference? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val screenHandler = Handler(Looper.getMainLooper())
    private var isStreaming = false

    private var resultCode: Int = Activity.RESULT_CANCELED
    private var resultData: Intent? = null

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateNotification("Remote (Sleep Mode)", "Battery saver active. Waiting for controller...")

        if (intent != null && intent.hasExtra("RESULT_CODE")) {
            resultCode = intent.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED)
            resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra("DATA", Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra("DATA")
            }
        }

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
                    prefs.isHostAwake = true
                    updateNotification("Remote (Active)", "Sharing screen & accepting touch...")
                    startScreenCapture()
                } else {
                    prefs.isHostAwake = false
                    stopScreenCapture()
                    updateNotification("Remote (Sleep Mode)", "Battery saver active. Waiting for controller...")
                }
            }

            override fun onCancelled(error: DatabaseError) {}
        }
        controlRef?.addValueEventListener(controlListener!!)
    }

    private fun startScreenCapture() {
        if (isStreaming || resultData == null) return
        isStreaming = true

        try {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, resultData!!)

            // Android 14+ (API 34+) এর জন্য বাধ্যতামূলক Callback
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopScreenCapture()
                }
            }, screenHandler)

            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)

            val width = 360
            val height = (360f * metrics.heightPixels / metrics.widthPixels).toInt()
            val density = metrics.densityDpi

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "PeerlessScreen",
                width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, screenHandler
            )

            // VirtualDisplay তৈরি হওয়ার ৩০০ms পর প্রথম ফ্রেম ক্যাপচার শুরু
            screenHandler.postDelayed({ captureLoop() }, 300L)
        } catch (e: Exception) {
            isStreaming = false
        }
    }

    private fun captureLoop() {
        if (!isStreaming) return

        val image = imageReader?.acquireLatestImage()
        if (image != null) {
            try {
                val planes = image.planes
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val rowPadding = rowStride - pixelStride * image.width

                val bitmap = Bitmap.createBitmap(
                    image.width + rowPadding / pixelStride,
                    image.height,
                    Bitmap.Config.ARGB_8888
                )
                bitmap.copyPixelsFromBuffer(buffer)
                val croppedBitmap = Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
                bitmap.recycle()

                val out = ByteArrayOutputStream()
                croppedBitmap.compress(Bitmap.CompressFormat.JPEG, 45, out)
                croppedBitmap.recycle()

                val base64Frame = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)

                val code = prefs.pairingCode
                if (code.isNotEmpty()) {
                    FirebaseDatabase.getInstance().getReference("pairings/$code/screen").setValue(base64Frame)
                }
            } catch (_: Exception) {
            } finally {
                image.close()
            }
        }

        if (isStreaming) {
            screenHandler.postDelayed({ captureLoop() }, 450L)
        }
    }

    private fun stopScreenCapture() {
        isStreaming = false
        screenHandler.removeCallbacksAndMessages(null)
        try {
            virtualDisplay?.release()
            virtualDisplay = null
            imageReader?.close()
            imageReader = null
            mediaProjection?.stop()
            mediaProjection = null
        } catch (_: Exception) {
        }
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
        stopScreenCapture()
        controlListener?.let { controlRef?.removeEventListener(it) }
        prefs.isHostAwake = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
