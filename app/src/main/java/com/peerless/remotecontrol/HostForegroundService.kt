package com.peerless.remotecontrol

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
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
    private var imageThread: HandlerThread? = null
    private var imageHandler: Handler? = null

    private var lastFrameSentTime = 0L
    private var isProjectionReady = false

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startServiceWithProperType("Remote (Active)", "Parental remote engine running...")

        if (intent != null && intent.hasExtra("RESULT_CODE") && !isProjectionReady) {
            val resultCode = intent.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED)
            val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra("DATA", Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra("DATA")
            }

            if (resultCode == Activity.RESULT_OK && resultData != null) {
                initMediaProjectionImmediately(resultCode, resultData)
            }
        }

        listenForControllerState()
        return START_STICKY
    }

    private fun startServiceWithProperType(title: String, text: String) {
        val notification = NotificationCompat.Builder(this, "HOST_CHANNEL")
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                101,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(101, notification)
        }
    }

    private fun initMediaProjectionImmediately(resultCode: Int, resultData: Intent) {
        try {
            imageThread = HandlerThread("ScreenCaptureThread").apply { start() }
            imageHandler = Handler(imageThread!!.looper)

            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, resultData)

            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    cleanupProjection()
                }
            }, imageHandler)

            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)

            val width = 360
            val height = (360f * metrics.heightPixels / metrics.widthPixels).toInt()
            val density = metrics.densityDpi

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    if (!prefs.isHostAwake || !prefs.isHostingActive) {
                        return@setOnImageAvailableListener
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastFrameSentTime < 500L) {
                        return@setOnImageAvailableListener
                    }
                    lastFrameSentTime = now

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

                    // যদি ফ্রেমটি সম্পূর্ণ কালো হয় তবে আপলোড স্কিপ করবে (Accessibility ফ্রেম দেখাবে)
                    if (isBitmapCompletelyBlack(croppedBitmap)) {
                        croppedBitmap.recycle()
                        return@setOnImageAvailableListener
                    }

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
            }, imageHandler)

            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "PeerlessScreen",
                width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, imageHandler
            )

            isProjectionReady = true
        } catch (e: Exception) {
            isProjectionReady = false
        }
    }

    // কালো স্ক্রিন ফিল্টার: ৫টি পয়েন্ট চেক করে যদি সব কালো হয় তবে ফ্রেম বাদ দেবে
    private fun isBitmapCompletelyBlack(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        val points = listOf(
            bmp.getPixel(w / 2, h / 2),
            bmp.getPixel(w / 4, h / 4),
            bmp.getPixel(3 * w / 4, h / 4),
            bmp.getPixel(w / 4, 3 * h / 4),
            bmp.getPixel(3 * w / 4, 3 * h / 4)
        )
        return points.all { Color.red(it) < 5 && Color.green(it) < 5 && Color.blue(it) < 5 }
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
                    startServiceWithProperType("Remote (Active)", "Sharing screen & accepting touch...")
                } else {
                    prefs.isHostAwake = false
                    startServiceWithProperType("Remote (Sleep Mode)", "Battery saver active. Waiting for controller...")
                }
            }

            override fun onCancelled(error: DatabaseError) {}
        }
        controlRef?.addValueEventListener(controlListener!!)
    }

    private fun cleanupProjection() {
        isProjectionReady = false
        try {
            virtualDisplay?.release()
            virtualDisplay = null
            imageReader?.close()
            imageReader = null
            mediaProjection?.stop()
            mediaProjection = null
            imageThread?.quitSafely()
            imageThread = null
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "HOST_CHANNEL",
                "Remote Hosting Service",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        cleanupProjection()
        controlListener?.let { controlRef?.removeEventListener(it) }
        prefs.isHostAwake = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
