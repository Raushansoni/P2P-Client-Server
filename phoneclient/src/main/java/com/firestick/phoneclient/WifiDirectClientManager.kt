package com.firestick.phoneclient

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import androidx.annotation.RequiresPermission

class WifiDirectClientManager(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(message: String)
        fun onConnected(groupOwnerAddress: String)
        fun onDisconnected(message: String)
        fun onError(message: String)
    }

    private val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel = manager.initialize(context, context.mainLooper, null)

    private val peers = ArrayList<WifiP2pDevice>(16)
    private var receiverRegistered = false

    data class PeerEntry(
        val name: String,
        val address: String
    )

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> requestPeers()
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> handleConnectionChanged(intent)
            }
        }
    }

    fun register() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        context.registerReceiver(receiver, filter)
        receiverRegistered = true
    }

    fun unregister() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(receiver) }
        receiverRegistered = false
    }

    fun disconnect() {
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                listener.onDisconnected("P2P disconnected")
            }

            override fun onFailure(reason: Int) {
                listener.onError("Disconnect failed: ${reasonToText(reason)} ($reason)")
            }
        })
    }

    @RequiresPermission(anyOf = [android.Manifest.permission.NEARBY_WIFI_DEVICES, android.Manifest.permission.ACCESS_FINE_LOCATION])
    fun discover(silentIfFailure: Boolean = false) {
        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                listener.onStatus("P2P discovery started")
            }

            override fun onFailure(reason: Int) {
                val shouldSuppress = silentIfFailure && reason == WifiP2pManager.BUSY
                if (!shouldSuppress) {
                    listener.onError("P2P discovery failed: ${reasonToText(reason)} ($reason)")
                } else {
                    listener.onStatus("P2P discovery busy; will retry")
                }
            }
        })
    }

    @RequiresPermission(anyOf = [android.Manifest.permission.NEARBY_WIFI_DEVICES, android.Manifest.permission.ACCESS_FINE_LOCATION])
    private fun requestPeers() {
        manager.requestPeers(channel) { list ->
            peers.clear()
            peers.addAll(list.deviceList)
            listener.onStatus("Peers found: ${peers.size}")
        }
    }

    @RequiresPermission(anyOf = [android.Manifest.permission.NEARBY_WIFI_DEVICES, android.Manifest.permission.ACCESS_FINE_LOCATION])
    fun connectToFirstPeerNamePrefix(
        prefix: String,
        silentIfNoPeer: Boolean = false,
        silentIfBusy: Boolean = false
    ) {
        val preferred = peers.firstOrNull { it.deviceName.startsWith(prefix, ignoreCase = true) }
        val target = preferred ?: peers.firstOrNull()
        if (target == null) {
            if (!silentIfNoPeer) {
                listener.onError("No P2P peers found. Tap Discover first, then retry Connect.")
            }
            return
        }

        val config = WifiP2pConfig().apply {
            deviceAddress = target.deviceAddress
            groupOwnerIntent = 0
            wps.setup = WpsInfo.PBC
        }

        // Clear stale P2P state from prior attempts before reconnecting.
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                performConnect(config, target.deviceName, preferred == null, silentIfBusy)
            }

            override fun onFailure(reason: Int) {
                performConnect(config, target.deviceName, preferred == null, silentIfBusy)
            }
        })
    }

    @RequiresPermission(anyOf = [android.Manifest.permission.NEARBY_WIFI_DEVICES, android.Manifest.permission.ACCESS_FINE_LOCATION])
    fun connectToPeer(
        peerAddress: String,
        silentIfBusy: Boolean = false
    ) {
        val target = peers.firstOrNull { it.deviceAddress.equals(peerAddress, ignoreCase = true) }
        if (target == null) {
            listener.onError("Selected peer is no longer available")
            return
        }
        val config = WifiP2pConfig().apply {
            deviceAddress = target.deviceAddress
            groupOwnerIntent = 0
            wps.setup = WpsInfo.PBC
        }
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                performConnect(config, target.deviceName, isFallback = false, silentIfBusy = silentIfBusy)
            }

            override fun onFailure(reason: Int) {
                performConnect(config, target.deviceName, isFallback = false, silentIfBusy = silentIfBusy)
            }
        })
    }

    fun getPeersSnapshot(): List<PeerEntry> {
        return peers.map { device ->
            PeerEntry(
                name = if (device.deviceName.isNullOrBlank()) "Unknown device" else device.deviceName,
                address = device.deviceAddress.orEmpty()
            )
        }
    }

    private fun handleConnectionChanged(intent: Intent) {
        val networkInfo = intent.getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
        if (networkInfo?.isConnected != true) {
            listener.onDisconnected("P2P disconnected")
            return
        }

        manager.requestConnectionInfo(channel) { info ->
            val groupOwnerAddress = info.groupOwnerAddress?.hostAddress
            if (groupOwnerAddress.isNullOrBlank()) {
                listener.onError("Connected but missing group owner IP")
                return@requestConnectionInfo
            }
            listener.onConnected(groupOwnerAddress)
        }
    }

    private fun reasonToText(reason: Int): String {
        return when (reason) {
            WifiP2pManager.ERROR -> "ERROR"
            WifiP2pManager.BUSY -> "BUSY"
            WifiP2pManager.P2P_UNSUPPORTED -> "P2P_UNSUPPORTED"
            else -> "UNKNOWN"
        }
    }

    private fun performConnect(
        config: WifiP2pConfig,
        targetName: String,
        isFallback: Boolean,
        silentIfBusy: Boolean
    ) {
        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (isFallback) {
                    listener.onStatus("Connecting to $targetName (fallback peer)")
                } else {
                    listener.onStatus("Connecting to $targetName")
                }
            }

            override fun onFailure(reason: Int) {
                val shouldSuppress = silentIfBusy && reason == WifiP2pManager.BUSY
                if (!shouldSuppress) {
                    listener.onError("Connect failed: ${reasonToText(reason)} ($reason)")
                } else {
                    listener.onStatus("Connect busy; will retry")
                }
            }
        })
    }
}
