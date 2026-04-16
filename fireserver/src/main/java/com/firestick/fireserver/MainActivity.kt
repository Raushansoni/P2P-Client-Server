package com.firestick.fireserver

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity(), WifiDirectHostManager.Listener {
    private companion object {
        private const val TAG = "FireHostMain"
        const val REQUEST_PERMISSIONS = 8101
    }

    private lateinit var statusText: TextView
    private lateinit var credentialsText: TextView
    private lateinit var hostManager: WifiDirectHostManager
    private var hostAutoStarted = false

    private fun startHostAndReceiver(statusMessage: String) {
        Log.i(TAG, statusMessage)
        hostManager.startGroupOwnerMode()
        ensureUdpReceiverRunning()
        statusText.text = statusMessage
        hostAutoStarted = true
    }

    private fun maybeAutoStartHost() {
        if (hostAutoStarted) return
        if (hasP2pPermissions()) {
            startHostAndReceiver("Auto-starting host + UDP receiver")
        }
    }

    private fun ensureUdpReceiverRunning(): Boolean {
        return runCatching {
            ContextCompat.startForegroundService(this, Intent(this, UdpReceiverService::class.java))
        }.onFailure { error ->
            statusText.text = "UDP receiver start failed: ${error.message ?: error.javaClass.simpleName}"
        }.isSuccess
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        credentialsText = findViewById(R.id.credentialsText)
        hostManager = WifiDirectHostManager(this, this)
        ensureUdpReceiverRunning()

        findViewById<Button>(R.id.btnStartHost).setOnClickListener {
            if (hasP2pPermissions()) {
                startHostAndReceiver("Starting host + UDP receiver")
            } else {
                requestP2pPermissions()
            }
        }

        findViewById<Button>(R.id.btnStopHost).setOnClickListener {
            hostManager.stopGroupOwnerMode()
        }

        findViewById<Button>(R.id.btnStartUdp).setOnClickListener {
            if (ensureUdpReceiverRunning()) {
                statusText.text = "UDP receiver service started"
            }
        }

        findViewById<Button>(R.id.btnStopUdp).setOnClickListener {
            stopService(Intent(this, UdpReceiverService::class.java))
            statusText.text = "UDP receiver service stopped"
        }

        if (!hasP2pPermissions()) {
            requestP2pPermissions()
        }
        maybeAutoStartHost()
    }

    override fun onStart() {
        super.onStart()
        hostManager.register()
    }

    override fun onResume() {
        super.onResume()
        maybeAutoStartHost()
    }

    override fun onStop() {
        super.onStop()
        hostManager.unregister()
    }

    override fun onStatus(message: String) {
        Log.i(TAG, message)
        statusText.text = message
    }

    override fun onError(message: String) {
        Log.e(TAG, message)
        statusText.text = message
    }

    override fun onCredentials(networkName: String, passphrase: String, groupOwnerIp: String) {
        credentialsText.text = "Wi-Fi Direct\nSSID: $networkName\nPassphrase: $passphrase\nGO IP: $groupOwnerIp"
        Log.i(TAG, "P2P credentials available for $networkName")
    }

    private fun hasP2pPermissions(): Boolean {
        return requiredPermissions().all { permission ->
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestP2pPermissions() {
        ActivityCompat.requestPermissions(this, requiredPermissions(), REQUEST_PERMISSIONS)
    }

    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }
}
