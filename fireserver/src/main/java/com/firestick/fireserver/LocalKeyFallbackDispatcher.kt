package com.firestick.fireserver

import android.app.Instrumentation
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.KeyEvent

object LocalKeyFallbackDispatcher {
    private const val TAG = "LocalKeyFallback"

    private val workerThread = HandlerThread("LocalKeyFallback", Thread.MAX_PRIORITY).apply { start() }
    private val workerHandler = Handler(workerThread.looper)
    private val instrumentation by lazy { Instrumentation() }

    fun dispatchMask(mask: Int) {
        if (mask == ControlBits.HEARTBEAT) return

        if ((mask and ControlBits.DPAD_UP) != 0) dispatchKey(KeyEvent.KEYCODE_DPAD_UP)
        if ((mask and ControlBits.DPAD_DOWN) != 0) dispatchKey(KeyEvent.KEYCODE_DPAD_DOWN)
        if ((mask and ControlBits.DPAD_LEFT) != 0) dispatchKey(KeyEvent.KEYCODE_DPAD_LEFT)
        if ((mask and ControlBits.DPAD_RIGHT) != 0) dispatchKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        if ((mask and ControlBits.ACTION_A) != 0) dispatchKey(KeyEvent.KEYCODE_DPAD_CENTER)
        if ((mask and ControlBits.ACTION_B) != 0) dispatchKey(KeyEvent.KEYCODE_BACK)
        if ((mask and ControlBits.ACTION_HOME) != 0) dispatchKey(KeyEvent.KEYCODE_HOME)
        if ((mask and ControlBits.ACTION_MENU) != 0) dispatchKey(KeyEvent.KEYCODE_MENU)
    }

    fun dispatchKeyCode(keyCode: Int) {
        dispatchKey(keyCode)
    }

    private fun dispatchKey(keyCode: Int) {
        workerHandler.post {
            Log.i(TAG, "Fallback injecting keyCode=$keyCode")

            // Try Instrumentation first
            val instrumentationOk = runCatching {
                instrumentation.sendKeyDownUpSync(keyCode)
            }.onSuccess {
                Log.i(TAG, "Instrumentation.sendKeyDownUpSync($keyCode) succeeded")
            }.onFailure { ex ->
                Log.w(TAG, "Instrumentation.sendKeyDownUpSync($keyCode) failed: ${ex.message}")
            }.isSuccess

            if (instrumentationOk) {
                return@post
            }

            // Fire TV launcher may block Instrumentation. Try shell command with delay
            val shellOk = runCatching {
                Log.i(TAG, "Attempting shell fallback: /system/bin/input keyevent $keyCode")
                val process = ProcessBuilder("/system/bin/input", "keyevent", keyCode.toString())
                    .redirectErrorStream(true)
                    .start()
                process.waitFor()  // Wait up to default timeout
                val exitCode = process.exitValue()
                if (exitCode == 0) {
                    Log.i(TAG, "Shell keyevent command succeeded for keyCode=$keyCode")
                    true
                } else {
                    Log.w(TAG, "Shell keyevent command failed with exit code=$exitCode for keyCode=$keyCode")
                    false
                }
            }.onFailure { ex ->
                Log.w(TAG, "Shell command execution failed: ${ex.message}")
            }.getOrDefault(false)

            if (shellOk) {
                return@post
            }

            Log.e(TAG, "FAILED: All key injection methods failed for keyCode=$keyCode - Accessibility Service may not be enabled")
        }
    }
}
