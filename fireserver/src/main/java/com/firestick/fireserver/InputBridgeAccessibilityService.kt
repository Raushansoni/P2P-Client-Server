package com.firestick.fireserver

import android.accessibilityservice.AccessibilityService
import android.app.Instrumentation
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class InputBridgeAccessibilityService : AccessibilityService() {
    private val workerThread = HandlerThread("InputBridgeWorker", Thread.MAX_PRIORITY)
    private lateinit var workerHandler: Handler

    private val instrumentation by lazy { Instrumentation() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        workerThread.start()
        workerHandler = Handler(workerThread.looper)
        instance = this
        Log.i(TAG, "Accessibility input bridge connected")
    }

    override fun onInterrupt() {
        // No-op.
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No-op.
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        workerThread.quitSafely()
        Log.i(TAG, "Accessibility input bridge destroyed")
    }

    private fun handleMask(mask: Int) {
        if (mask == ControlBits.HEARTBEAT) return

        Log.i(TAG, "Received control mask: $mask")

        if ((mask and ControlBits.DPAD_UP) != 0) injectKey(KeyEvent.KEYCODE_DPAD_UP)
        if ((mask and ControlBits.DPAD_DOWN) != 0) injectKey(KeyEvent.KEYCODE_DPAD_DOWN)
        if ((mask and ControlBits.DPAD_LEFT) != 0) injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        if ((mask and ControlBits.DPAD_RIGHT) != 0) injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        if ((mask and ControlBits.ACTION_A) != 0) injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        if ((mask and ControlBits.ACTION_B) != 0) injectKey(KeyEvent.KEYCODE_BACK)
        if ((mask and ControlBits.ACTION_HOME) != 0) injectKey(KeyEvent.KEYCODE_HOME)
        if ((mask and ControlBits.ACTION_MENU) != 0) injectKey(KeyEvent.KEYCODE_MENU)
    }

    private fun injectKey(keyCode: Int) {
        workerHandler.post {
            Log.i(TAG, "Injecting keyCode=$keyCode")
            // Instrumentation input can fail on some Fire OS builds without elevated privileges.
            runCatching { instrumentation.sendKeyDownUpSync(keyCode) }
                .onFailure { Log.w(TAG, "Instrumentation sendKeyDownUpSync failed", it) }
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }
                    .onFailure { Log.w(TAG, "performGlobalAction BACK failed", it) }
            }
            if (keyCode == KeyEvent.KEYCODE_HOME) {
                runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }
                    .onFailure { Log.w(TAG, "performGlobalAction HOME failed", it) }
            }
        }
    }

    companion object {
        private const val TAG = "InputBridgeSvc"

        @Volatile
        private var instance: InputBridgeAccessibilityService? = null

        fun isActive(): Boolean = instance != null

        fun dispatchMask(mask: Int) {
            instance?.handleMask(mask)
        }
    }
}
