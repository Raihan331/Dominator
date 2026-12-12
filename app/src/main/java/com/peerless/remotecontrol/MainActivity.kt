package com.peerless.remotecontrol

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.firebase.database.*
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

    // Host Views
    private lateinit var layoutHost: LinearLayout
    private lateinit var etHostCode: EditText
    private lateinit var btnConnect: Button
    private lateinit var btnToggleHosting: Button

    private var isControlling = false
    private var currentGeneratedCode = ""
    private var pairListener: ValueEventListener? = null
    private var controlTriggerListener: ValueEventListener? = null

    // অ্যাপ থেকে বের হলে ১ মিনিট পর কন্ট্রোলিং বন্ধ করার হ্যান্ডলার
    private val backgroundTimeoutHandler = Handler(Looper.getMainLooper())
    private val stopControllingRunnable = Runnable {
        if (isControlling) {
            setControllingState(false)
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

        layoutHost = findViewById(R.id.layoutHost)
        etHostCode = findViewById(R.id.etHostCode)
        btnConnect = findViewById(R.id.btnConnect)
        btnToggleHosting = findViewById(R.id.btnToggleHosting)

        setupListeners()
    }

    // ১. ফোনের নিজস্ব লক (PIN/Pattern/Fingerprint) ভেরিফিকেশন
    private fun authenticateDeviceLock() {
        val biometricManager = BiometricManager.from(this)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL

        if (biometricManager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            // ডিভাইসে কোনো লক সেট করা না থাকলে সরাসরি প্রবেশ করবে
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

    // পেয়ার করা থাকলে রিস্টার্ট বা অ্যাপ ওপেনের পর আগের অবস্থা ফিরিয়ে আনা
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
        // Controller বাটন ক্লিক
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

        // Host বাটন ক্লিক
        btnHost.setOnClickListener {
            if (prefs.isPaired && prefs.role == "CONTROLLER") {
                Toast.makeText(this, "Already paired as Controller! Unpair first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showHostUI(prefs.isPaired)
        }

        // New Code বাটন
        btnNewCode.setOnClickListener {
            if (prefs.isPaired) return@setOnClickListener
            if (currentGeneratedCode.isNotEmpty()) {
                pairListener?.let { db.child(currentGeneratedCode).child("paired").removeEventListener(it) }
                db.child(currentGeneratedCode).removeValue()
            }
            val newCode = generateRandomCode()
            tvRandomCode.text = newCode
        }

        // Host Connect বাটন
        btnConnect.setOnClickListener {
            val inputCode = etHostCode.text.toString().trim()
            if (inputCode.length != 6) {
                Toast.makeText(this, "Enter valid 6-digit code", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            connectToController(inputCode)
        }

        // Start / Stop Controlling বাটন
        btnToggleControlling.setOnClickListener {
            if (!prefs.isPaired) {
                Toast.makeText(this, "Pair with a Host first!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            setControllingState(!isControlling)
        }

        // Start / Stop Hosting বাটন
        btnToggleHosting.setOnClickListener {
            val nextState = !prefs.isHostingActive
            setHostingState(nextState)
        }

        // Unpair বাটন
        btnUnpair.setOnClickListener {
            val code = prefs.pairingCode
            if (code.isNotEmpty()) {
                pairListener?.let { db.child(code).child("paired").removeEventListener(it) }
                controlTriggerListener?.let { db.child(code).child("controlling").removeEventListener(it) }
                db.child(code).removeValue()
            }
            setControllingState(false)
            setHostingState(false)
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

        // রিমোট কমান্ড বাটনসমূহ
        findViewById<Button>(R.id.btnCmdBack).setOnClickListener { sendCommand("BACK") }
        findViewById<Button>(R.id.btnCmdHome).setOnClickListener { sendCommand("HOME") }
        findViewById<Button>(R.id.btnCmdCenterTap).setOnClickListener { sendCommand("TAP_CENTER") }
    }

    private fun generateRandomCode(): String {
        val code = Random.nextInt(100000, 999999).toString()
        currentGeneratedCode = code
        registerCodeInFirebase(code)
        return code
    }

    private fun registerCodeInFirebase(code: String) {
        val data = mapOf("paired" to false, "controlling" to false, "hosting" to false, "cmd" to "NONE")
        db.child(code).setValue(data)

        pairListener?.let { db.child(code).child("paired").removeEventListener(it) }
        pairListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val paired = snapshot.getValue(Boolean::class.java) ?: false
                if (paired && !prefs.isPaired) {
                    prefs.isPaired = true
                    prefs.role = "CONTROLLER"
                    prefs.pairingCode = code

                    btnNewCode.isEnabled = false // পেয়ার হওয়ার পর New Code Deactivated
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

    // Controller Start Controlling চাপার সাথে সাথেই Hosting চালু হওয়ার লিসেনার
    private fun listenForControllerTrigger(code: String) {
        controlTriggerListener?.let { db.child(code).child("controlling").removeEventListener(it) }
        controlTriggerListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val controllerActive = snapshot.getValue(Boolean::class.java) ?: false
                if (controllerActive && !prefs.isHostingActive && prefs.isPaired) {
                    setHostingState(true)
                }
            }
            override fun onCancelled(error: DatabaseError) {}
        }
        db.child(code).child("controlling").addValueEventListener(controlTriggerListener!!)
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
        } else {
            btnToggleControlling.text = "Start Controlling"
            layoutRemotePad.visibility = View.GONE
        }
    }

    private fun setHostingState(active: Boolean) {
        prefs.isHostingActive = active
        val code = prefs.pairingCode
        if (code.isNotEmpty()) {
            db.child(code).child("hosting").setValue(active)
        }

        val serviceIntent = Intent(this, HostForegroundService::class.java)
        if (active) {
            btnToggleHosting.text = "Stop Hosting"
            ContextCompat.startForegroundService(this, serviceIntent)
            Toast.makeText(this, "Hosting Started", Toast.LENGTH_SHORT).show()
        } else {
            prefs.isHostAwake = false
            btnToggleHosting.text = "Start Hosting"
            stopService(serviceIntent)
            Toast.makeText(this, "Hosting Stopped", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendCommand(cmd: String) {
        if (!isControlling) return
        val code = prefs.pairingCode
        db.child(code).child("cmd").setValue(cmd)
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

    // Controller অ্যাপ থেকে বের হলে ১ মিনিট কাউন্টডাউন শুরু
    override fun onStop() {
        super.onStop()
        if (prefs.role == "CONTROLLER" && isControlling) {
            backgroundTimeoutHandler.postDelayed(stopControllingRunnable, 60_000L) // ৬০,০০০ ms = ১ মিনিট
        }
    }

    // ১ মিনিটের মধ্যে ফিরে আসলে টাইমার বাতিল হবে
    override fun onStart() {
        super.onStart()
        backgroundTimeoutHandler.removeCallbacks(stopControllingRunnable)
    }
}
