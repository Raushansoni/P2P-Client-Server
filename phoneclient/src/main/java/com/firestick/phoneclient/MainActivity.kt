package com.firestick.phoneclient

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity(), WifiDirectClientManager.Listener {
    private companion object {
        private const val TAG = "PhoneClientMain"
        const val REQUEST_PERMISSIONS = 7001
        const val P2P_HOST_NAME_PREFIX = "FireStickP2PHost"
        const val UDP_PORT = 50505
        const val PREFS_NAME = "fast_connect_prefs"
        const val KEY_LAST_GO_IP = "last_go_ip"
        const val DISCOVERY_INTERVAL_MS = 12_000L
        const val CONNECT_INTERVAL_MS = 3_000L
        const val BUSY_COOLDOWN_MS = 5_000L
    }

    private lateinit var statusText: TextView
    private lateinit var wifiDirectClientManager: WifiDirectClientManager
    private lateinit var udpClientEngine: UdpClientEngine
    private var autoConnectJob: Job? = null
    private var locationPromptShown = false
    private var lastDiscoverAttemptAtMs = 0L
    private var lastConnectAttemptAtMs = 0L
    private var isP2pConnected = false
    private var isConnectInFlight = false
    private var connectAttemptStartedAtMs = 0L
    private var p2pBusyUntilMs = 0L

    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        udpClientEngine = UdpClientEngine(
            port = UDP_PORT,
            onStatus = { message ->
                Log.i(TAG, "UDP: $message")
                runOnUiThread { statusText.text = message }
            }
        )
        wifiDirectClientManager = WifiDirectClientManager(this, this)

        val touchListener = UltraLowLatencyTouchListener(udpClientEngine)
        findViewById<Button>(R.id.btnUp).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnDown).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnLeft).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnRight).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnA).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnB).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnHome).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnMenu).setOnTouchListener(touchListener)

        findViewById<Button>(R.id.btnDiscover).setOnClickListener {
            if (!hasP2pPermissions()) {
                requestP2pPermissions()
                return@setOnClickListener
            }
            if (!ensureLocationEnabled()) {
                return@setOnClickListener
            }
            if (!canAttemptP2pNow()) {
                statusText.text = "P2P busy, please wait a moment"
                return@setOnClickListener
            }
            wifiDirectClientManager.discover()
        }

        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            if (!hasP2pPermissions()) {
                requestP2pPermissions()
                return@setOnClickListener
            }
            if (!ensureLocationEnabled()) {
                return@setOnClickListener
            }
            if (!canAttemptP2pNow()) {
                statusText.text = "P2P busy, please wait a moment"
                return@setOnClickListener
            }
            wifiDirectClientManager.connectToFirstPeerNamePrefix(P2P_HOST_NAME_PREFIX)
        }

        if (!hasP2pPermissions()) {
            requestP2pPermissions()
        }
    }

    override fun onStart() {
        super.onStart()
        wifiDirectClientManager.register()
        maybeWarmStartFromCachedEndpoint()
        ensureLocationEnabled()
        startAutoConnectLoop()
    }

    override fun onStop() {
        super.onStop()
        autoConnectJob?.cancel()
        autoConnectJob = null
        wifiDirectClientManager.unregister()
        udpClientEngine.stop()
    }

    override fun onStatus(message: String) {
        if (message.startsWith("Connecting to", ignoreCase = true)) {
            isConnectInFlight = true
            connectAttemptStartedAtMs = System.currentTimeMillis()
        }
        Log.i(TAG, message)
        statusText.text = message
    }

    override fun onConnected(groupOwnerAddress: String) {
        isP2pConnected = true
        isConnectInFlight = false
        p2pBusyUntilMs = 0L
        Log.i(TAG, "Connected to GO: $groupOwnerAddress:$UDP_PORT")
        statusText.text = "Connected to GO: $groupOwnerAddress:$UDP_PORT"
        prefs.edit().putString(KEY_LAST_GO_IP, groupOwnerAddress).apply()
        val ip = runCatching { java.net.InetAddress.getByName(groupOwnerAddress) }.getOrNull()
        if (ip == null) {
            Log.e(TAG, "Invalid GO address: $groupOwnerAddress")
            statusText.text = "Invalid GO address: $groupOwnerAddress"
            return
        }
        restartUdp(ip)
    }

    override fun onDisconnected(message: String) {
        isP2pConnected = false
        isConnectInFlight = false
        Log.w(TAG, message)
        statusText.text = message
        lifecycleScope.launch(Dispatchers.IO) {
            udpClientEngine.stop()
        }
    }

    override fun onError(message: String) {
        if (message.contains("BUSY", ignoreCase = true)) {
            p2pBusyUntilMs = System.currentTimeMillis() + BUSY_COOLDOWN_MS
        }
        if (message.startsWith("Connect failed", ignoreCase = true)) {
            isP2pConnected = false
            isConnectInFlight = false
        }
        if (isP2pConnected && message.startsWith("Connect failed", ignoreCase = true)) {
            // Ignore stale connect callback noise after an established session.
            return
        }
        Log.e(TAG, message)
        statusText.text = message
    }

    override fun onResume() {
        super.onResume()
        if (isLocationEnabled()) {
            locationPromptShown = false
        }
    }

    private fun startAutoConnectLoop() {
        if (autoConnectJob?.isActive == true) return
        autoConnectJob = lifecycleScope.launch {
            while (isActive) {
                if (hasP2pPermissions() && isLocationEnabled()) {
                    if (isP2pConnected) {
                        delay(1_500L)
                        continue
                    }

                    val now = System.currentTimeMillis()
                    if (isConnectInFlight && now - connectAttemptStartedAtMs > 20_000L) {
                        isConnectInFlight = false
                    }
                    if (now < p2pBusyUntilMs) {
                        delay(1_500L)
                        continue
                    }
                    if (now - lastDiscoverAttemptAtMs >= DISCOVERY_INTERVAL_MS) {
                        lastDiscoverAttemptAtMs = now
                        wifiDirectClientManager.discover(silentIfFailure = true)
                    }
                    if (!isP2pConnected && !isConnectInFlight && now - lastConnectAttemptAtMs >= CONNECT_INTERVAL_MS) {
                        lastConnectAttemptAtMs = now
                        wifiDirectClientManager.connectToFirstPeerNamePrefix(
                            P2P_HOST_NAME_PREFIX,
                            silentIfNoPeer = true,
                            silentIfBusy = true
                        )
                    }
                } else if (!isLocationEnabled()) {
                    statusText.text = "Enable Location to use Wi-Fi Direct discovery"
                }
                delay(1_500L)
            }
        }
    }

    private fun ensureLocationEnabled(): Boolean {
        val enabled = isLocationEnabled()
        if (enabled) return true

        statusText.text = "Enable Location for Wi-Fi Direct, then return to the app"
        if (!locationPromptShown) {
            locationPromptShown = true
            runCatching {
                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
        }
        return false
    }

    private fun isLocationEnabled(): Boolean {
        val locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager.isLocationEnabled
        } else {
            val gps = runCatching { locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
            val network = runCatching { locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)
            gps || network
        }
    }

    private fun maybeWarmStartFromCachedEndpoint() {
        val cachedIp = prefs.getString(KEY_LAST_GO_IP, null).orEmpty()
        if (cachedIp.isBlank()) return
        val ip = runCatching { java.net.InetAddress.getByName(cachedIp) }.getOrNull() ?: return
        restartUdp(ip)
        statusText.text = "Warm reconnect attempt: $cachedIp:$UDP_PORT"
    }

    private fun restartUdp(ip: java.net.InetAddress) {
        lifecycleScope.launch(Dispatchers.IO) {
            udpClientEngine.stop()
            udpClientEngine.start(ip)
        }
    }

    private fun hasP2pPermissions(): Boolean {
        val required = requiredPermissions()
        return required.all { permission ->
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestP2pPermissions() {
        ActivityCompat.requestPermissions(this, requiredPermissions(), REQUEST_PERMISSIONS)
    }

    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun canAttemptP2pNow(): Boolean {
        val now = System.currentTimeMillis()
        if (isP2pConnected) return false
        return now >= p2pBusyUntilMs
    }
}
