package com.kinetix.controller.v2

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.kinetix.controller.v2.system.HapticsManager
import com.kinetix.controller.v2.system.InputSender
import com.kinetix.controller.v2.ui.components.ABXYGroup
import com.kinetix.controller.v2.ui.components.BumperView
import com.kinetix.controller.v2.ui.components.CenterButtonsView
import com.kinetix.controller.v2.ui.components.DPadGroup
import com.kinetix.controller.v2.ui.components.JoystickView
import com.kinetix.controller.v2.ui.components.TriggerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

/**
 * Full-screen immersive landscape Xbox 360 virtual controller screen.
 *
 * - Runs binary UDP input & rumble up to 240 Hz (~4.16 ms) with immediate event dispatch.
 * - Works 100% offline over Wi-Fi LAN or direct Mobile Hotspot.
 * - Keeps screen awake via FLAG_KEEP_SCREEN_ON.
 */
class ControllerActivity : AppCompatActivity(), WebSocketClient.ConnectionListener {

    private lateinit var haptics: HapticsManager
    private lateinit var gyroManager: GyroscopeManager
    private var inputSender: InputSender? = null

    private var wsClient: WebSocketClient? = null
    private var udpSender: UdpInputSender? = null
    private var serverIp = "192.168.1.100"
    private var wsPort = 8765
    private var udpPort = 5743
    private var playerIndex = 0
    private var currentRateHz = 240
    private var wsConnected = false

    private lateinit var leftJoystick: JoystickView
    private lateinit var rightJoystick: JoystickView
    private lateinit var dpadGroup: DPadGroup
    private lateinit var actionButtons: ABXYGroup
    private lateinit var triggerLT: TriggerView
    private lateinit var triggerRT: TriggerView
    private lateinit var bumperLB: BumperView
    private lateinit var bumperRB: BumperView
    private lateinit var centerBtns: CenterButtonsView

    // HUD views
    private lateinit var hudStatusDot: View
    private lateinit var hudStatusText: TextView
    private lateinit var hudLatencyText: TextView
    private lateinit var hudRateText: TextView
    private lateinit var hudSettingsBtn: ImageButton

    // Quick settings overlay views
    private lateinit var quickSettingsOverlay: View
    private lateinit var qsIpInput: EditText
    private lateinit var qsVibSwitch: SwitchCompat
    private lateinit var qsVibLabel: TextView
    private lateinit var qsVibSeekBar: SeekBar
    private lateinit var qsRate60: Button
    private lateinit var qsRate120: Button
    private lateinit var qsRate240: Button

    private var gyroLoopJob: Job? = null
    private val currentState = ControllerState()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_controller)
        goImmersive()

        serverIp = intent.getStringExtra("server_ip")
            ?: getSharedPreferences("kinetix", MODE_PRIVATE).getString("last_ip", "192.168.1.100")
            ?: "192.168.1.100"
        wsPort = intent.getIntExtra("ws_port", 8765)
        udpPort = intent.getIntExtra("udp_port", 5743)

        haptics = HapticsManager(this)
        gyroManager = GyroscopeManager(this)

        val profile = ControllerProfile.getActive(this)
        currentRateHz = profile.sendRateHz.coerceIn(60, 240)
        haptics.enabled = profile.vibrationEnabled
        haptics.intensityMultipler = profile.vibrationIntensity
        if (profile.gyroEnabled && gyroManager.isAvailable) {
            gyroManager.sensitivity = profile.gyroSensitivity
            gyroManager.start()
        }

        bindControllerViews()
        bindHudAndQuickSettings(profile)
        loadLayoutOffsets()

        startNetworking()
    }

    private fun bindControllerViews() {
        leftJoystick = findViewById(R.id.left_joystick)
        rightJoystick = findViewById(R.id.right_joystick)
        dpadGroup = findViewById(R.id.dpad_view)
        actionButtons = findViewById(R.id.action_buttons)
        triggerLT = findViewById(R.id.trigger_lt)
        triggerRT = findViewById(R.id.trigger_rt)
        bumperLB = findViewById(R.id.bumper_lb)
        bumperRB = findViewById(R.id.bumper_rb)
        centerBtns = findViewById(R.id.center_buttons)

        bumperLB.label = "LB"
        bumperRB.label = "RB"
        triggerLT.label = "LT"
        triggerRT.label = "RT"

        leftJoystick.haptics = haptics
        rightJoystick.haptics = haptics
        dpadGroup.haptics = haptics
        actionButtons.haptics = haptics
        triggerLT.haptics = haptics
        triggerRT.haptics = haptics
        bumperLB.haptics = haptics
        bumperRB.haptics = haptics
        centerBtns.haptics = haptics

        leftJoystick.onPositionChanged = { x, y ->
            currentState.lx = x
            currentState.ly = y
            dispatchImmediate()
        }
        rightJoystick.onPositionChanged = { x, y ->
            if (!gyroManager.enabled) {
                currentState.rx = x
                currentState.ry = y
                dispatchImmediate()
            }
        }
        triggerLT.onValueChanged = { v ->
            currentState.lt = v
            dispatchImmediate()
        }
        triggerRT.onValueChanged = { v ->
            currentState.rt = v
            dispatchImmediate()
        }
        bumperLB.onStateChanged = { p ->
            currentState.lb = p
            dispatchImmediate()
        }
        bumperRB.onStateChanged = { p ->
            currentState.rb = p
            dispatchImmediate()
        }
        centerBtns.onStateChanged = { start, select ->
            currentState.start = start
            currentState.select = select
            dispatchImmediate()
        }
        dpadGroup.onDpadChanged = { dir ->
            currentState.dpad = dir
            dispatchImmediate()
        }
        actionButtons.onStateChanged = { st ->
            currentState.a = st.a
            currentState.b = st.b
            currentState.x = st.x
            currentState.y = st.y
            dispatchImmediate()
        }
    }

    private fun bindHudAndQuickSettings(profile: ControllerProfile) {
        hudStatusDot = findViewById(R.id.hud_status_dot)
        hudStatusText = findViewById(R.id.hud_status_text)
        hudLatencyText = findViewById(R.id.hud_latency_text)
        hudRateText = findViewById(R.id.hud_rate_text)
        hudSettingsBtn = findViewById(R.id.hud_settings_btn)

        quickSettingsOverlay = findViewById(R.id.quick_settings_overlay)
        qsIpInput = findViewById(R.id.qs_ip_input)
        qsVibSwitch = findViewById(R.id.qs_vib_switch)
        qsVibLabel = findViewById(R.id.qs_vib_label)
        qsVibSeekBar = findViewById(R.id.qs_vib_seekbar)
        qsRate60 = findViewById(R.id.qs_rate_60)
        qsRate120 = findViewById(R.id.qs_rate_120)
        qsRate240 = findViewById(R.id.qs_rate_240)

        qsIpInput.setText(serverIp)
        qsVibSwitch.isChecked = profile.vibrationEnabled
        val vibPct = (profile.vibrationIntensity * 100).toInt().coerceIn(0, 100)
        qsVibSeekBar.progress = vibPct
        qsVibLabel.text = "Vibration Strength: $vibPct%"
        updateRateButtons(currentRateHz)
        updateHudStatus(connected = false)
        hudRateText.text = "$currentRateHz Hz"

        hudSettingsBtn.setOnClickListener {
            qsIpInput.setText(serverIp)
            quickSettingsOverlay.visibility = View.VISIBLE
        }

        findViewById<Button>(R.id.qs_close_btn).setOnClickListener {
            quickSettingsOverlay.visibility = View.GONE
            goImmersive()
        }

        findViewById<Button>(R.id.qs_reconnect_btn).setOnClickListener {
            val newIp = qsIpInput.text.toString().trim()
            if (!isValidIp(newIp)) {
                Toast.makeText(this, "Enter a valid IPv4 address", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            serverIp = newIp
            getSharedPreferences("kinetix", MODE_PRIVATE).edit()
                .putString("last_ip", newIp)
                .apply()
            quickSettingsOverlay.visibility = View.GONE
            goImmersive()
            restartNetworking()
        }

        qsVibSwitch.setOnCheckedChangeListener { _, checked ->
            haptics.enabled = checked
            if (!checked) haptics.stopRumble()
            ControllerProfile.updateActive(this) { it.copy(vibrationEnabled = checked) }
        }

        qsVibSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                qsVibLabel.text = "Vibration Strength: $progress%"
                val strength = progress / 100f
                haptics.intensityMultipler = strength
                if (fromUser) {
                    ControllerProfile.updateActive(this@ControllerActivity) {
                        it.copy(vibrationIntensity = strength)
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        qsRate60.setOnClickListener { applyPollingRate(60) }
        qsRate120.setOnClickListener { applyPollingRate(120) }
        qsRate240.setOnClickListener { applyPollingRate(240) }

        findViewById<Button>(R.id.qs_edit_layout_btn).setOnClickListener {
            quickSettingsOverlay.visibility = View.GONE
            startActivity(Intent(this, EditorActivity::class.java))
        }

        findViewById<Button>(R.id.qs_disconnect_btn).setOnClickListener {
            finish()
        }
    }

    private fun applyPollingRate(hz: Int) {
        currentRateHz = hz
        udpSender?.sendRateHz = hz
        hudRateText.text = "$hz Hz"
        updateRateButtons(hz)
        ControllerProfile.updateActive(this) { it.copy(sendRateHz = hz) }
        if (gyroManager.enabled) startGyroLoop()
    }

    private fun updateRateButtons(hz: Int) {
        val active = ColorStateList.valueOf(Color.parseColor("#E94560"))
        val inactive = ColorStateList.valueOf(Color.parseColor("#1E2434"))
        qsRate60.backgroundTintList = if (hz == 60) active else inactive
        qsRate120.backgroundTintList = if (hz == 120) active else inactive
        qsRate240.backgroundTintList = if (hz == 240) active else inactive
    }

    private fun dispatchImmediate() {
        inputSender?.send(currentState, immediate = true)
    }

    private fun startGyroLoop() {
        gyroLoopJob?.cancel()
        if (!gyroManager.enabled) return
        val intervalMs = (1000L / currentRateHz).coerceAtLeast(4L)
        gyroLoopJob = lifecycleScope.launch(Dispatchers.Default) {
            while (isActive && gyroManager.enabled) {
                currentState.rx = gyroManager.gyroX
                currentState.ry = gyroManager.gyroY
                inputSender?.send(currentState, immediate = false)
                delay(intervalMs)
            }
        }
    }

    private fun loadLayoutOffsets() {
        val root = findViewById<View>(R.id.root_container)
        root.post {
            val prefs = getSharedPreferences("kinetix_layout", Context.MODE_PRIVATE)
            val jsonStr = prefs.getString("layout_offsets_v3", null) ?: return@post
            try {
                val json = JSONObject(jsonStr)
                val w = root.width.toFloat()
                val h = root.height.toFloat()
                if (w == 0f || h == 0f) return@post

                val views = mapOf(
                    "left" to leftJoystick,
                    "right" to rightJoystick,
                    "dpad" to dpadGroup,
                    "abxy" to actionButtons,
                    "lt" to triggerLT,
                    "rt" to triggerRT,
                    "lb" to bumperLB,
                    "rb" to bumperRB,
                    "center" to centerBtns
                )
                views.forEach { (id, v) ->
                    val obj = json.optJSONObject(id)
                    if (obj != null) {
                        v.translationX = obj.getDouble("tx").toFloat() * w
                        v.translationY = obj.getDouble("ty").toFloat() * h
                        v.scaleX = obj.getDouble("scaleX").toFloat()
                        v.scaleY = obj.getDouble("scaleY").toFloat()
                        val visible = obj.optBoolean("visible", true)
                        v.visibility = if (visible) View.VISIBLE else View.GONE
                    }
                }
            } catch (_: Exception) {}
        }
    }

    // ── Networking ──

    private fun startNetworking() {
        startUdpSender(udpPort, playerIndex)
        lifecycleScope.launch(Dispatchers.IO) { connectWebSocket() }
    }

    private fun restartNetworking() {
        wsConnected = false
        updateHudStatus(false)
        hudLatencyText.text = "-- ms"
        wsClient?.disconnect()
        udpSender?.stop()
        startNetworking()
    }

    private fun startUdpSender(port: Int, slot: Int) {
        udpSender?.stop()
        val sender = UdpInputSender(serverIp, port, slot).apply {
            sendRateHz = currentRateHz
            onRumbleReceived = { large, small ->
                haptics.applyRumble(large, small)
            }
            onLatencyUpdated = { rttMs ->
                runOnUiThread {
                    hudLatencyText.text = "$rttMs ms"
                    hudLatencyText.setTextColor(
                        when {
                            rttMs <= 8 -> Color.parseColor("#2ECC71")
                            rttMs <= 20 -> Color.parseColor("#00E5FF")
                            else -> Color.parseColor("#F39C12")
                        }
                    )
                    if (!wsConnected) {
                        updateHudStatus(true)
                    }
                }
            }
            onRateMeasured = { measuredHz ->
                runOnUiThread {
                    val displayHz = if (measuredHz > 0) measuredHz else currentRateHz
                    hudRateText.text = "$displayHz Hz"
                }
            }
        }
        sender.start()
        udpSender = sender
        inputSender = InputSender(sender, wsClient)
        sender.updateState(currentState, immediate = true)
    }

    private fun connectWebSocket() {
        try {
            val client = WebSocketClient("ws://$serverIp:$wsPort", this)
            client.onMessage = { msg -> handleServerMessage(msg) }
            wsClient = client
            inputSender = InputSender(udpSender, client)
            client.connect()
        } catch (_: Exception) {}
    }

    private fun handleServerMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString("type") == "assigned") {
                val slot = json.optInt("player", 0)
                val port = json.optInt("udp_port", udpPort)
                if (json.optString("status") == "ok") {
                    playerIndex = slot
                    udpPort = port
                    runOnUiThread {
                        if (udpSender == null || udpSender?.playerId != slot) {
                            startUdpSender(port, slot)
                        } else {
                            udpSender?.playerId = slot
                        }
                        updateHudStatus(true)
                    }
                } else {
                    runOnUiThread {
                        Toast.makeText(this, json.optString("message", "Server full"), Toast.LENGTH_LONG).show()
                    }
                }
            }
        } catch (_: Exception) {}
    }

    override fun onConnected() {
        wsConnected = true
        val prefs = getSharedPreferences("kinetix", MODE_PRIVATE)
        val deviceId = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }
        val regMsg = JSONObject().apply {
            put("type", "register")
            put("device_id", deviceId)
            put("device_name", "${Build.MANUFACTURER} ${Build.MODEL}")
        }
        wsClient?.sendRaw(regMsg.toString())
        runOnUiThread { updateHudStatus(true) }
    }

    override fun onDisconnected(reason: String) {
        wsConnected = false
        runOnUiThread { updateHudStatus(false) }
    }

    override fun onError(error: String) {
        wsConnected = false
        runOnUiThread { updateHudStatus(false) }
    }

    private fun updateHudStatus(connected: Boolean) {
        val mode = detectNetworkMode()
        if (connected) {
            hudStatusDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2ECC71"))
            hudStatusText.text = "$mode • P${playerIndex + 1}"
        } else {
            hudStatusDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F39C12"))
            hudStatusText.text = "$mode • Pairing"
        }
    }

    private fun detectNetworkMode(): String {
        if (serverIp.startsWith("192.168.43.") ||
            serverIp.startsWith("192.168.137.") ||
            serverIp.startsWith("172.20.10.")
        ) {
            return "Hotspot"
        }
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                if (name.contains("ap") || name.contains("rndis") || name.contains("swlan")) {
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        if (addrs.nextElement() is Inet4Address) return "Hotspot"
                    }
                }
            }
        } catch (_: Exception) {}
        return "Offline LAN"
    }

    private fun isValidIp(ip: String): Boolean {
        val parts = ip.split(".")
        if (parts.size != 4) return false
        return try { parts.all { it.toInt() in 0..255 } } catch (_: Exception) { false }
    }

    // ── Lifecycle ──

    override fun onResume() {
        super.onResume()
        goImmersive()
        loadLayoutOffsets()
        val profile = ControllerProfile.getActive(this)
        haptics.enabled = profile.vibrationEnabled
        haptics.intensityMultipler = profile.vibrationIntensity
        if (profile.gyroEnabled && gyroManager.isAvailable && !gyroManager.enabled) {
            gyroManager.sensitivity = profile.gyroSensitivity
            gyroManager.start()
        }
        startGyroLoop()
    }

    override fun onPause() {
        super.onPause()
        gyroLoopJob?.cancel()
        haptics.stopRumble()
        if (gyroManager.enabled) gyroManager.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        gyroLoopJob?.cancel()
        haptics.release()
        udpSender?.stop()
        wsClient?.disconnect()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    private fun goImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).let { c ->
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        supportActionBar?.hide()
    }
}
