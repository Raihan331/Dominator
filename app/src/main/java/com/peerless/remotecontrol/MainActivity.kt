package com.peerless.remotecontrol

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.firebase.database.*
import kotlin.math.hypot
import kotlin.random.Random

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private val db = FirebaseDatabase.getInstance().getReference("pairings")

    private lateinit var btnHost: Button
    private lateinit var btnController: Button
    private lateinit var btnUnpair: Button

    // Controller Views
    private lateinit var layoutController: LinearLayout
    private lateinit var tvRandomCode: TextView
    private lateinit var btnNewCode: Button
    private lateinit var btnToggleControlling: Button
    private lateinit var layoutRemotePad: LinearLayout
    private lateinit var ivRemoteScreen: ImageView

    // Host Views
    private lateinit var layoutHost: LinearLayout
    private lateinit var etHostCode: EditText
    private lateinit var btnConnect: Button
    private lateinit var btnToggleHosting: Button
    private lateinit var btnOpenAccessibility: Button

    private var isControlling = false
    private var currentGeneratedCode = ""
    private var pairListener: ValueEventListener? = null
    private var controlTriggerListener: ValueEventListener? = null
    private var screenStreamListener: ValueEventListener? = null

    private var downX = 0f
    private var downY = 0f

    private val backgroundTimeoutHandler = Handler(Looper.getMainLooper())
    private val stopControllingRunnable = Runnable {
        if (isControlling) {
            setControllingState(false)
        }
    }

    // Host ফোনের স্ক্রিন শেয়ারিং পারমিশন লঞ্চার
    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startHostServiceWithProjection(result.resultCode, result.data!!)
        } else {
            Toast.makeText(this, "Screen Share Permission Denied!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = PrefsManager(this)
        requestNotificationPermissionIfNeeded()
        initViews()
        authenticateDeviceLock()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
    }

    private fun initViews() {
        btnHost = findViewById(R.id.btnHost)
        btnController = findViewById(R.id.btnController)
        btnUnpair = findViewById(R.id.btnUnpair)

        layoutController = findViewById(R.id.layoutController)
        tvRandomCode = findViewById(R.id.tvRandomCode)
        btnNewCode = findViewById(R.id.btnNewCode)
        btnToggleControlling = findViewById(R.id.btnToggleControlling)
        layoutRemotePad = findViewById(R.id.layoutRemotePad)
        ivRemoteScreen = findViewById(R.id.ivRemoteScreen)

        layoutHost = findViewById(R.id.layoutHost)
        etHostCode = findViewById(R.id.etHostCode)
        btnConnect = findViewById(R.id.btnConnect)
        btnToggleHosting = findViewById(R.id.btnToggleHosting)
        btnOpenAccessibility = findViewById(R.id.btnOpenAccessibility)

        setupListeners()
        setupRemoteScreenTouch()
    }

    private fun authenticateDeviceLock() {
        val biometricManager = BiometricManager.from(this)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL

        if (biometricManager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            restoreSavedState()
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val biometricPrompt = BiometricPrompt(this, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    restoreSavedState()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    Toast.makeText(applicationContext, "Authentication Required!", Toast.LENGTH_SHORT).show()
                    finish()
                }
            })

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock PEERLESS Remote")
            .setSubtitle("Verify your phone lock to continue")
            .setAllowedAuthenticators(authenticators)
            .build()

        biometricPrompt.authenticate(promptInfo)
    }

    private fun restoreSavedState() {
        if (prefs.isPaired) {
            btnUnpair.isEnabled = true
            if (prefs.role == "CONTROLLER") {
                showControllerUI(prefs.pairingCode, isAlreadyPaired = true)
            } else if (prefs.role == "HOST") {
                showHostUI(isAlreadyPaired = true)
            }
        }
    }

    private fun setupListeners() {
        btnController.setOnClickListener {
            if (prefs.isPaired && prefs.role == "HOST") {
                Toast.makeText(this, "Already paired as Host! Unpair first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val code = if (prefs.isPaired) {
                prefs.pairingCode
            } else if (currentGeneratedCode.isNotEmpty()) {
                currentGeneratedCode
            } else {
                generateRandomCode()
            }
            showControllerUI(code, prefs.isPaired)
        }

        btnHost.setOnClickListener {
            if (prefs.isPaired && prefs.role == "CONTROLLER") {
                Toast.makeText(this, "Already paired as Controller! Unpair first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showHostUI(prefs.isPaired)
        }

        btnNewCode.setOnClickListener {
            if (prefs.isPaired) return@setOnClickListener
            if (currentGeneratedCode.isNotEmpty()) {
                pairListener?.let { db.child(currentGeneratedCode).child("paired").removeEventListener(it) }
                db.child(currentGeneratedCode).removeValue()
            }
            val newCode = generateRandomCode()
            tvRandomCode.text = newCode
        }

        btnConnect.setOnClickListener {
            val inputCode = etHostCode.text.toString().trim()
            if (inputCode.length != 6) {
                Toast.makeText(this, "Enter valid 6-digit code", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            connectToController(inputCode)
        }

        btnToggleControlling.setOnClickListener {
            if (!prefs.isPaired) {
                Toast.makeText(this, "Pair with a Host first!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            setControllingState(!isControlling)
        }

        btnToggleHosting.setOnClickListener {
            if (!prefs.isHostingActive) {
                requestScreenCapturePermission()
            } else {
                stopHostingService()
            }
        }

        btnOpenAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "Enable PEERLESS Remote in Accessibility", Toast.LENGTH_LONG).show()
        }

        btnUnpair.setOnClickListener {
            val code = prefs.pairingCode
            if (code.isNotEmpty()) {
                pairListener?.let { db.child(code).child("paired").removeEventListener(it) }
                controlTriggerListener?.let { db.child(code).child("controlling").removeEventListener(it) }
                screenStreamListener?.let { db.child(code).child("screen").removeEventListener(it) }
                db.child(code).removeValue()
            }
            setControllingState(false)
            stopHostingService()
            prefs.unpairAll()
            currentGeneratedCode = ""

            btnUnpair.isEnabled = false
            etHostCode.setText("")
            etHostCode.isEnabled = true
            btnConnect.isEnabled = true
            btnToggleHosting.visibility = View.GONE
            layoutController.visibility = View.GONE
            layoutHost.visibility = View.GONE
            Toast.makeText(this, "Unpaired Successfully", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnCmdBack).setOnClickListener { sendNavigationAction("BACK") }
        findViewById<Button>(R.id.btnCmdHome).setOnClickListener { sendNavigationAction("HOME") }
        findViewById<Button>(R.id.btnCmdRecents).setOnClickListener { sendNavigationAction("RECENTS") }
    }

    // লাইভ স্ক্রিনের উপর যেকোনো জায়গায় টাচ এবং সোয়াইপ ডিটেকশন
    @SuppressLint("ClickableViewAccessibility")
    private fun setupRemoteScreenTouch() {
        ivRemoteScreen.setOnTouchListener { view, event ->
            if (!isControlling || view.width == 0 || view.height == 0) return@setOnTouchListener false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val upX = event.x
                    val upY = event.y
                    val distance = hypot((upX - downX).toDouble(), (upY - downY).toDouble())

                    val x1Pct = (downX / view.width).coerceIn(0f, 1f).toDouble()
                    val y1Pct = (downY / view.height).coerceIn(0f, 1f).toDouble()

                    val code = prefs.pairingCode
                    if (distance < 25) {
                        // সিঙ্গেল ট্যাপ
                        val actionData = mapOf("type" to "TAP", "x1" to x1Pct, "y1" to y1Pct)
                        db.child(code).child("action").setValue(actionData)
                    } else {
                        // সোয়াইপ / স্ক্রল
                        val x2Pct = (upX / view.width).coerceIn(0f, 1f).toDouble()
                        val y2Pct = (upY / view.height).coerceIn(0f, 1f).toDouble()
                        val actionData = mapOf(
                            "type" to "SWIPE",
                            "x1" to x1Pct, "y1" to y1Pct,
                            "x2" to x2Pct, "y2" to y2Pct
                        )
                        db.child(code).child("action").setValue(actionData)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun sendNavigationAction(type: String) {
        if (!isControlling) return
        val code = prefs.pairingCode
        db.child(code).child("action").setValue(mapOf("type" to type))
    }

    private fun generateRandomCode(): String {
        val code = Random.nextInt(100000, 999999).toString()
        currentGeneratedCode = code
        registerCodeInFirebase(code)
        return code
    }

    private fun registerCodeInFirebase(code: String) {
        val data = mapOf("paired" to false, "controlling" to false, "hosting" to false)
        db.child(code).setValue(data)

        pairListener?.let { db.child(code).child("paired").removeEventListener(it) }
        pairListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val paired = snapshot.getValue(Boolean::class.java) ?: false
                if (paired && !prefs.isPaired) {
                    prefs.isPaired = true
                    prefs.role = "CONTROLLER"
                    prefs.pairingCode = code

                    btnNewCode.isEnabled = false
                    btnUnpair.isEnabled = true
                    Toast.makeText(this@MainActivity, "Pairing Success!", Toast.LENGTH_SHORT).show()
                }
            }
            override fun onCancelled(error: DatabaseError) {}
        }
        db.child(code).child("paired").addValueEventListener(pairListener!!)
    }

    private fun connectToController(code: String) {
        db.child(code).get().addOnSuccessListener { snapshot ->
            if (snapshot.exists()) {
                db.child(code).child("paired").setValue(true)
                prefs.isPaired = true
                prefs.role = "HOST"
                prefs.pairingCode = code

                btnUnpair.isEnabled = true
                etHostCode.isEnabled = false
                btnConnect.isEnabled = false
                btnToggleHosting.visibility = View.VISIBLE

                Toast.makeText(this, "Pairing Success!", Toast.LENGTH_SHORT).show()
                listenForControllerTrigger(code)
            } else {
                Toast.makeText(this, "Pairing Failed! Invalid Code.", Toast.LENGTH_SHORT).show()
            }
        }.addOnFailureListener {
            Toast.makeText(this, "Pairing Failed! Network Error.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun listenForControllerTrigger(code: String) {
        controlTriggerListener?.let { db.child(code).child("controlling").removeEventListener(it) }
        controlTriggerListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val controllerActive = snapshot.getValue(Boolean::class.java) ?: false
                if (controllerActive && !prefs.isHostingActive && prefs.isPaired) {
                    requestScreenCapturePermission()
                }
            }
            override fun onCancelled(error: DatabaseError) {}
        }
        db.child(code).child("controlling").addValueEventListener(controlTriggerListener!!)
    }

    private fun requestScreenCapturePermission() {
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun startHostServiceWithProjection(resultCode: Int, data: Intent) {
        prefs.isHostingActive = true
        val code = prefs.pairingCode
        if (code.isNotEmpty()) {
            db.child(code).child("hosting").setValue(true)
        }

        val serviceIntent = Intent(this, HostForegroundService::class.java).apply {
            putExtra("RESULT_CODE", resultCode)
            putExtra("DATA", data)
        }
        btnToggleHosting.text = "Stop Hosting"
        ContextCompat.startForegroundService(this, serviceIntent)
        Toast.makeText(this, "Hosting & Screen Share Started", Toast.LENGTH_SHORT).show()
    }

    private fun stopHostingService() {
        prefs.isHostingActive = false
        prefs.isHostAwake = false
        val code = prefs.pairingCode
        if (code.isNotEmpty()) {
            db.child(code).child("hosting").setValue(false)
        }
        btnToggleHosting.text = "Start Hosting"
        stopService(Intent(this, HostForegroundService::class.java))
    }

    private fun setControllingState(active: Boolean) {
        isControlling = active
        val code = prefs.pairingCode
        if (code.isNotEmpty()) {
            db.child(code).child("controlling").setValue(active)
        }

        if (active) {
            btnToggleControlling.text = "Stop Controlling"
            layoutRemotePad.visibility = View.VISIBLE
            startReceivingScreenStream(code)
        } else {
            btnToggleControlling.text = "Start Controlling"
            layoutRemotePad.visibility = View.GONE
            screenStreamListener?.let { db.child(code).child("screen").removeEventListener(it) }
        }
    }

    // Host ফোনের লাইভ স্ক্রিন রিসিভ করে Controller-এর স্ক্রিনে দেখানো
    private fun startReceivingScreenStream(code: String) {
        screenStreamListener?.let { db.child(code).child("screen").removeEventListener(it) }
        screenStreamListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val base64 = snapshot.getValue(String::class.java) ?: return
                try {
                    val bytes = Base64.decode(base64, Base64.NO_WRAP)
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bitmap != null) {
                        ivRemoteScreen.setImageBitmap(bitmap)
                    }
                } catch (_: Exception) {
                }
            }
            override fun onCancelled(error: DatabaseError) {}
        }
        db.child(code).child("screen").addValueEventListener(screenStreamListener!!)
    }

    private fun showControllerUI(code: String, isAlreadyPaired: Boolean) {
        layoutHost.visibility = View.GONE
        layoutController.visibility = View.VISIBLE
        tvRandomCode.text = code
        btnNewCode.isEnabled = !isAlreadyPaired
        btnToggleControlling.text = if (isControlling) "Stop Controlling" else "Start Controlling"
    }

    private fun showHostUI(isAlreadyPaired: Boolean) {
        layoutController.visibility = View.GONE
        layoutHost.visibility = View.VISIBLE
        if (isAlreadyPaired) {
            etHostCode.setText(prefs.pairingCode)
            etHostCode.isEnabled = false
            btnConnect.isEnabled = false
            btnToggleHosting.visibility = View.VISIBLE
            btnToggleHosting.text = if (prefs.isHostingActive) "Stop Hosting" else "Start Hosting"
            listenForControllerTrigger(prefs.pairingCode)
        }
    }

    override fun onStop() {
        super.onStop()
        if (prefs.role == "CONTROLLER" && isControlling) {
            backgroundTimeoutHandler.postDelayed(stopControllingRunnable, 60_000L)
        }
    }

    override fun onStart() {
        super.onStart()
        backgroundTimeoutHandler.removeCallbacks(stopControllingRunnable)
    }
}
