package com.firestick.fireserver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

class UdpReceiverService : Service() {
    private companion object {
        const val CHANNEL_ID = "p2p_receiver_channel"
        const val NOTIFICATION_ID = 2201
        const val UDP_PORT = 50505
        const val TAG = "UdpReceiverService"
    }

    private lateinit var udpServerEngine: UdpServerEngine
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        runCatching {
            createChannel()
            startForeground(NOTIFICATION_ID, buildNotification())
        }.onFailure {
            Log.e(TAG, "Failed to enter foreground", it)
            stopSelf()
            return
        }

        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fireserver:udp").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure {
            Log.w(TAG, "Wake lock unavailable; continuing without it", it)
        }

        udpServerEngine = UdpServerEngine(
            port = UDP_PORT,
            onMask = { mask ->
                val isAccessibilityActive = InputBridgeAccessibilityService.isActive()
                Log.i(TAG, "Received control mask=$mask, accessibilityActive=$isAccessibilityActive")
                if (isAccessibilityActive) {
                    Log.i(TAG, "Using AccessibilityService for mask dispatch")
                    InputBridgeAccessibilityService.dispatchMask(mask)
                } else {
                    Log.i(TAG, "Using LocalKeyFallbackDispatcher for mask dispatch")
                    LocalKeyFallbackDispatcher.dispatchMask(mask)
                }
            },
            onStatus = { message -> Log.i(TAG, message) }
        )
        if (!udpServerEngine.start()) {
            Log.e(TAG, "UDP receiver failed to start")
            stopSelf()
        }
    }

    override fun onDestroy() {
        udpServerEngine.stop()
        runCatching { wakeLock?.release() }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "P2P Receiver",
            NotificationManager.IMPORTANCE_MIN
        )
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("P2P Receiver Active")
            .setContentText("Listening for controller UDP bytes")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
    }
}
