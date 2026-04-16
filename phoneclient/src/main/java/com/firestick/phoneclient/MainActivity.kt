package com.firestick.phoneclient

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.view.View
import android.widget.RelativeLayout
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity(), WifiDirectClientManager.Listener {
    private companion object {
        private const val TAG = "PhoneClientMain"
        const val REQUEST_PERMISSIONS = 7001
        const val P2P_HOST_NAME_PREFIX = "FireStickP2PHost"
        const val UDP_PORT = 50505
        const val PREFS_NAME = "fast_connect_prefs"
        const val KEY_LAST_GO_IP = "last_go_ip"
        const val KEY_LEFT_HANDED = "left_handed_layout"

        const val MENU_DISCOVER = 101
        const val MENU_CONNECT = 102
        const val MENU_DISCONNECT = 103
        const val MENU_RECONNECT = 104
        const val MENU_SWAP_HAND = 105
    }

    private enum class ConnectionState {
        DISCONNECTED,
        CONNECTING,
        CONNECTED
    }

    private lateinit var statusText: TextView
    private lateinit var connectionDot: View
    private lateinit var connectionLabel: TextView
    private lateinit var leftCluster: LinearLayout
    private lateinit var rightCluster: RelativeLayout
    private lateinit var wifiDirectClientManager: WifiDirectClientManager
    private lateinit var udpClientEngine: UdpClientEngine
    private var locationPromptShown = false
    private var isP2pConnected = false
    private var buttonMask = 0
    private var joystickMask = 0
    private var lastCombinedMask = -1
    private var connectionState = ConnectionState.DISCONNECTED

    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        connectionDot = findViewById(R.id.connectionDot)
        connectionLabel = findViewById(R.id.connectionLabel)
        leftCluster = findViewById(R.id.leftCluster)
        rightCluster = findViewById(R.id.rightCluster)

        applyLeftHandedLayout(prefs.getBoolean(KEY_LEFT_HANDED, false))
        renderConnectionState(ConnectionState.DISCONNECTED, "Offline")

        udpClientEngine = UdpClientEngine(
            port = UDP_PORT,
            onStatus = { message ->
                Log.i(TAG, "UDP: $message")
                runOnUiThread {
                    statusText.text = message
                    if (message.contains("connecting", ignoreCase = true)) {
                        renderConnectionState(ConnectionState.CONNECTING, "Connecting")
                    }
                }
            }
        )
        wifiDirectClientManager = WifiDirectClientManager(this, this)

        val touchListener = UltraLowLatencyTouchListener { mask ->
            buttonMask = mask
            pushCombinedMask()
        }
        findViewById<Button>(R.id.btnUp).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnDown).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnLeft).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnRight).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnHome).setOnTouchListener(touchListener)
        findViewById<Button>(R.id.btnMenu).setOnTouchListener(touchListener)

        findViewById<JoystickView>(R.id.leftJoystick).setListener(object : JoystickView.Listener {
            override fun onDirectionMaskChanged(mask: Int) {
                joystickMask = mask
                pushCombinedMask()
            }
        })

        findViewById<ImageButton>(R.id.btnHamburger).setOnClickListener { anchor ->
            showMenu(anchor)
        }

        if (!hasP2pPermissions()) {
            requestP2pPermissions()
        }
    }

    override fun onStart() {
        super.onStart()
        wifiDirectClientManager.register()
        ensureLocationEnabled()
    }

    override fun onStop() {
        super.onStop()
        wifiDirectClientManager.unregister()
        udpClientEngine.stop()
    }

    override fun onStatus(message: String) {
        Log.i(TAG, message)
        statusText.text = message
        if (message.startsWith("Connecting", ignoreCase = true) || message.contains("busy", ignoreCase = true)) {
            renderConnectionState(ConnectionState.CONNECTING, "Connecting")
        }
    }

    override fun onConnected(groupOwnerAddress: String) {
        isP2pConnected = true
        Log.i(TAG, "Connected to GO: $groupOwnerAddress:$UDP_PORT")
        statusText.text = "Connected to GO: $groupOwnerAddress:$UDP_PORT"
        renderConnectionState(ConnectionState.CONNECTED, "Connected")
        prefs.edit().putString(KEY_LAST_GO_IP, groupOwnerAddress).apply()
        val ip = runCatching { java.net.InetAddress.getByName(groupOwnerAddress) }.getOrNull()
        if (ip == null) {
            Log.e(TAG, "Invalid GO address: $groupOwnerAddress")
            statusText.text = "Invalid GO address: $groupOwnerAddress"
            renderConnectionState(ConnectionState.DISCONNECTED, "Offline")
            return
        }
        restartUdp(ip)
    }

    override fun onDisconnected(message: String) {
        isP2pConnected = false
        Log.w(TAG, message)
        statusText.text = message
        renderConnectionState(ConnectionState.DISCONNECTED, "Offline")
        lifecycleScope.launch(Dispatchers.IO) {
            udpClientEngine.stop()
        }
    }

    override fun onError(message: String) {
        Log.e(TAG, message)
        statusText.text = message
        if (!isP2pConnected) {
            renderConnectionState(ConnectionState.DISCONNECTED, "Offline")
        }
    }

    override fun onResume() {
        super.onResume()
        if (isLocationEnabled()) {
            locationPromptShown = false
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

    private fun reconnectLastEndpoint() {
        val cachedIp = prefs.getString(KEY_LAST_GO_IP, null).orEmpty()
        if (cachedIp.isBlank()) {
            statusText.text = "No last connected server cached"
            return
        }
        val ip = runCatching { java.net.InetAddress.getByName(cachedIp) }.getOrNull() ?: return
        restartUdp(ip)
        statusText.text = "Reconnected to cached endpoint: $cachedIp:$UDP_PORT"
        renderConnectionState(ConnectionState.CONNECTING, "Connecting")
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

    private fun pushCombinedMask() {
        val combined = (buttonMask or joystickMask) and 0xFF
        if (combined == lastCombinedMask) return
        lastCombinedMask = combined
        udpClientEngine.offerMask(combined, flushImmediately = true)
    }

    private fun renderConnectionState(state: ConnectionState, label: String) {
        connectionState = state
        connectionLabel.text = label
        val dot = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        when (state) {
            ConnectionState.CONNECTED -> dot.setColor(Color.parseColor("#2EE67E"))
            ConnectionState.CONNECTING -> dot.setColor(Color.parseColor("#FFB300"))
            ConnectionState.DISCONNECTED -> dot.setColor(Color.parseColor("#EF5350"))
        }
        connectionDot.background = dot
    }

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, MENU_DISCOVER, 0, "Discover peers")
        popup.menu.add(0, MENU_CONNECT, 1, "Connect (peer list)")
        popup.menu.add(0, MENU_DISCONNECT, 2, "Disconnect")
        popup.menu.add(0, MENU_RECONNECT, 3, "Reconnect last")
        popup.menu.add(0, MENU_SWAP_HAND, 4, "Toggle left-handed")

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_DISCOVER -> {
                    if (!verifyP2pPrerequisites()) return@setOnMenuItemClickListener true
                    renderConnectionState(ConnectionState.CONNECTING, "Connecting")
                    wifiDirectClientManager.discover()
                }

                MENU_CONNECT -> {
                    if (!verifyP2pPrerequisites()) return@setOnMenuItemClickListener true
                    showPeerPicker()
                }

                MENU_DISCONNECT -> {
                    wifiDirectClientManager.disconnect()
                }

                MENU_RECONNECT -> {
                    reconnectLastEndpoint()
                }

                MENU_SWAP_HAND -> {
                    val leftHanded = !prefs.getBoolean(KEY_LEFT_HANDED, false)
                    prefs.edit().putBoolean(KEY_LEFT_HANDED, leftHanded).apply()
                    applyLeftHandedLayout(leftHanded)
                }
            }
            true
        }
        popup.show()
    }

    private fun showPeerPicker() {
        val peers = wifiDirectClientManager.getPeersSnapshot()
        if (peers.isEmpty()) {
            statusText.text = "No peers found. Use Discover peers first."
            return
        }
        val labels = peers.map { peer -> "${peer.name} (${peer.address})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Connect to peer")
            .setItems(labels) { _, which ->
                renderConnectionState(ConnectionState.CONNECTING, "Connecting")
                wifiDirectClientManager.connectToPeer(peers[which].address)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun verifyP2pPrerequisites(): Boolean {
        if (!hasP2pPermissions()) {
            requestP2pPermissions()
            return false
        }
        if (!ensureLocationEnabled()) {
            return false
        }
        return true
    }

    private fun applyLeftHandedLayout(leftHanded: Boolean) {
        val leftParams = leftCluster.layoutParams as RelativeLayout.LayoutParams
        val rightParams = rightCluster.layoutParams as RelativeLayout.LayoutParams

        leftParams.removeRule(RelativeLayout.ALIGN_PARENT_START)
        leftParams.removeRule(RelativeLayout.ALIGN_PARENT_END)
        leftParams.removeRule(RelativeLayout.CENTER_HORIZONTAL)
        rightParams.removeRule(RelativeLayout.ALIGN_PARENT_START)
        rightParams.removeRule(RelativeLayout.ALIGN_PARENT_END)
        rightParams.removeRule(RelativeLayout.CENTER_HORIZONTAL)

        if (leftHanded) {
            leftParams.addRule(RelativeLayout.ALIGN_PARENT_END)
            leftParams.addRule(RelativeLayout.CENTER_VERTICAL)

            rightParams.addRule(RelativeLayout.ALIGN_PARENT_START)
            rightParams.addRule(RelativeLayout.CENTER_VERTICAL)
        } else {
            leftParams.addRule(RelativeLayout.ALIGN_PARENT_START)
            leftParams.addRule(RelativeLayout.CENTER_VERTICAL)

            rightParams.addRule(RelativeLayout.ALIGN_PARENT_END)
            rightParams.addRule(RelativeLayout.CENTER_VERTICAL)
        }

        leftCluster.layoutParams = leftParams
        rightCluster.layoutParams = rightParams
    }
}
