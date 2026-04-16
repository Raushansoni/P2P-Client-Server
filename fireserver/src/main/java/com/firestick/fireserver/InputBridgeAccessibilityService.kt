package com.firestick.fireserver

import android.accessibilityservice.AccessibilityService
import android.app.Instrumentation
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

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

        if ((mask and ControlBits.DPAD_UP) != 0 && !navigateFocus(View.FOCUS_UP)) {
            injectKey(KeyEvent.KEYCODE_DPAD_UP)
        }
        if ((mask and ControlBits.DPAD_DOWN) != 0 && !navigateFocus(View.FOCUS_DOWN)) {
            injectKey(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        if ((mask and ControlBits.DPAD_LEFT) != 0 && !navigateFocus(View.FOCUS_LEFT)) {
            injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        }
        if ((mask and ControlBits.DPAD_RIGHT) != 0 && !navigateFocus(View.FOCUS_RIGHT)) {
            injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        }
        if ((mask and ControlBits.ACTION_A) != 0 && !clickFocusedNode()) {
            injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        if ((mask and ControlBits.ACTION_B) != 0) injectKey(KeyEvent.KEYCODE_BACK)
        if ((mask and ControlBits.ACTION_HOME) != 0) injectKey(KeyEvent.KEYCODE_HOME)
        if ((mask and ControlBits.ACTION_MENU) != 0) injectKey(KeyEvent.KEYCODE_MENU)
    }

    private fun navigateFocus(direction: Int): Boolean {
        val root = rootInActiveWindow ?: run {
            Log.w(TAG, "No active root for focus navigation")
            return false
        }

        val focused =
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                ?: root

        val next = focused.focusSearch(direction)
        if (next != null) {
            val focusOk = next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val a11yFocusOk = next.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
            val ok = focusOk || a11yFocusOk
            Log.i(TAG, "navigateFocus direction=$direction result=$ok")
            return ok
        }

        val scrollFallback = when (direction) {
            View.FOCUS_DOWN, View.FOCUS_RIGHT -> root.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            View.FOCUS_UP, View.FOCUS_LEFT -> root.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            else -> false
        }
        Log.i(TAG, "navigateFocus direction=$direction fallbackScroll=$scrollFallback")
        return scrollFallback
    }

    private fun clickFocusedNode(): Boolean {
        val root = rootInActiveWindow ?: run {
            Log.w(TAG, "No active root for click")
            return false
        }

        val focused =
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                ?: root

        val clickOk = focused.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Log.i(TAG, "clickFocusedNode result=$clickOk")
        return clickOk
    }

    private fun injectKey(keyCode: Int) {
        workerHandler.post {
            Log.i(TAG, "Injecting keyCode=$keyCode via Accessibility Service")
            // Instrumentation input can fail on some Fire OS builds without elevated privileges.
            val instrumentationOk = runCatching { instrumentation.sendKeyDownUpSync(keyCode) }
                .onSuccess { Log.i(TAG, "Instrumentation.sendKeyDownUpSync($keyCode) succeeded") }
                .onFailure { ex -> Log.w(TAG, "Instrumentation.sendKeyDownUpSync($keyCode) failed: ${ex.message}") }
                .isSuccess

            if (!instrumentationOk && keyCode != KeyEvent.KEYCODE_HOME && keyCode != KeyEvent.KEYCODE_BACK) {
                LocalKeyFallbackDispatcher.dispatchKeyCode(keyCode)
                return@post
            }

            if (keyCode == KeyEvent.KEYCODE_BACK) {
                val globalBackOk = runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }
                    .onSuccess { Log.i(TAG, "performGlobalAction(BACK) succeeded") }
                    .onFailure { ex -> Log.w(TAG, "performGlobalAction(BACK) failed: ${ex.message}") }
                    .getOrDefault(false)
                if (!globalBackOk && !instrumentationOk) {
                    LocalKeyFallbackDispatcher.dispatchKeyCode(keyCode)
                }
            }
            if (keyCode == KeyEvent.KEYCODE_HOME) {
                val globalHomeOk = runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }
                    .onSuccess { Log.i(TAG, "performGlobalAction(HOME) succeeded") }
                    .onFailure { ex -> Log.w(TAG, "performGlobalAction(HOME) failed: ${ex.message}") }
                    .getOrDefault(false)
                if (!globalHomeOk && !instrumentationOk) {
                    LocalKeyFallbackDispatcher.dispatchKeyCode(keyCode)
                }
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
