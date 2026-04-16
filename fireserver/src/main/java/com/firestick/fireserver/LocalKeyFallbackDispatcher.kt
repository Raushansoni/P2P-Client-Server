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

    private fun dispatchKey(keyCode: Int) {
        workerHandler.post {
            Log.i(TAG, "Fallback injecting keyCode=$keyCode")

            val instrumentationOk = runCatching {
                instrumentation.sendKeyDownUpSync(keyCode)
            }.isSuccess

            if (instrumentationOk) {
                return@post
            }

            // Some Fire OS builds block Instrumentation for non-system apps.
            val shellOk = runCatching {
                val process = ProcessBuilder("/system/bin/input", "keyevent", keyCode.toString())
                    .redirectErrorStream(true)
                    .start()
                val exitCode = process.waitFor()
                exitCode == 0
            }.getOrDefault(false)

            if (!shellOk) {
                Log.w(TAG, "Fallback key injection failed for keyCode=$keyCode")
            }
        }
    }
}
