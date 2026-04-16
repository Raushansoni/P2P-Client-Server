package com.firestick.fireserver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.os.Handler
import android.os.Looper

class WifiDirectHostManager(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(message: String)
        fun onError(message: String)
        fun onCredentials(networkName: String, passphrase: String, groupOwnerIp: String)
    }

    private val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val channel = manager?.initialize(context, context.mainLooper, null)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false

    private fun isAvailable(): Boolean {
        if (manager == null) {
            listener.onError("Wi-Fi Direct service not available on this Fire TV device")
            return false
        }
        if (channel == null) {
            listener.onError("Wi-Fi Direct channel initialization failed")
            return false
        }
        return true
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val networkInfo = intent.getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
                    if (networkInfo?.isConnected == true) {
                        if (!isAvailable()) return
                        val nonNullManager = manager ?: return
                        val nonNullChannel = channel ?: return
                        nonNullManager.requestConnectionInfo(nonNullChannel) { info ->
                            val ip = info.groupOwnerAddress?.hostAddress ?: "unknown"
                            listener.onStatus("P2P group active. GO IP: $ip")
                            publishGroupCredentials(ip)
                        }
                    }
                }
            }
        }
    }

    fun register() {
        if (!isAvailable()) return
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        }
        context.registerReceiver(receiver, filter)
        receiverRegistered = true
    }

    fun unregister() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(receiver) }
        receiverRegistered = false
    }

    fun startGroupOwnerMode() {
        if (!isAvailable()) return
        val nonNullManager = manager ?: return
        val nonNullChannel = channel ?: return
        nonNullManager.removeGroup(nonNullChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                createGroupWithRetry(1)
            }

            override fun onFailure(reason: Int) {
                // Group may already be absent; still try to create a fresh GO.
                createGroupWithRetry(1)
            }
        })
    }

    fun stopGroupOwnerMode() {
        if (!isAvailable()) return
        val nonNullManager = manager ?: return
        val nonNullChannel = channel ?: return
        nonNullManager.removeGroup(nonNullChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                listener.onStatus("P2P group removed")
            }

            override fun onFailure(reason: Int) {
                listener.onError("removeGroup failed: $reason")
            }
        })
    }

    private fun advertiseServiceName() {
        if (!isAvailable()) return
        val nonNullManager = manager ?: return
        val nonNullChannel = channel ?: return
        val txt = mapOf("role" to "host", "proto" to "udp")
        val serviceInfo = WifiP2pDnsSdServiceInfo.newInstance("FireStickP2PHost", "_gamepad._udp", txt)
        nonNullManager.addLocalService(nonNullChannel, serviceInfo, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                listener.onStatus("Service advertised: FireStickP2PHost")
            }

            override fun onFailure(reason: Int) {
                listener.onError("Service advertise failed: ${reasonToText(reason)} ($reason)")
            }
        })
    }

    private fun createGroupWithRetry(attempt: Int) {
        if (!isAvailable()) return
        val nonNullManager = manager ?: return
        val nonNullChannel = channel ?: return
        val maxAttempts = 4

        nonNullManager.createGroup(nonNullChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                listener.onStatus("P2P Group Owner created")
                advertiseServiceName()
                // Give framework a moment to finalize group metadata before querying credentials.
                mainHandler.postDelayed({ publishGroupCredentials("unknown") }, 500L)
            }

            override fun onFailure(reason: Int) {
                if (reason == WifiP2pManager.BUSY && attempt < maxAttempts) {
                    val nextAttempt = attempt + 1
                    listener.onStatus("P2P busy, retrying host start ($nextAttempt/$maxAttempts)")
                    mainHandler.postDelayed({ createGroupWithRetry(nextAttempt) }, 700L)
                    return
                }
                listener.onError("createGroup failed: ${reasonToText(reason)} ($reason)")
            }
        })
    }

    private fun reasonToText(reason: Int): String {
        return when (reason) {
            WifiP2pManager.ERROR -> "ERROR"
            WifiP2pManager.BUSY -> "BUSY"
            WifiP2pManager.P2P_UNSUPPORTED -> "P2P_UNSUPPORTED"
            else -> "UNKNOWN"
        }
    }

    private fun publishGroupCredentials(groupOwnerIp: String, attempt: Int = 1) {
        if (!isAvailable()) return
        val nonNullManager = manager ?: return
        val nonNullChannel = channel ?: return
        val maxAttempts = 8

        nonNullManager.requestGroupInfo(nonNullChannel) { group: WifiP2pGroup? ->
            val networkName = group?.networkName.orEmpty()
            val passphrase = group?.passphrase.orEmpty()
            if (networkName.isBlank() || passphrase.isBlank()) {
                if (attempt < maxAttempts) {
                    mainHandler.postDelayed({ publishGroupCredentials(groupOwnerIp, attempt + 1) }, 500L)
                }
                return@requestGroupInfo
            }
            listener.onCredentials(networkName, passphrase, groupOwnerIp)
        }
    }
}
