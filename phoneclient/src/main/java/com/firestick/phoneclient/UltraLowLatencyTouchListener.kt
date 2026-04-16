package com.firestick.phoneclient

import android.view.MotionEvent
import android.view.View

class UltraLowLatencyTouchListener(
    private val udpClientEngine: UdpClientEngine
) : View.OnTouchListener {
    @Volatile
    private var pressedMask: Int = 0

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        val bit = bitForViewId(view.id)
        if (bit == 0) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                pressedMask = pressedMask or bit
                udpClientEngine.offerMask(pressedMask, flushImmediately = true)
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_CANCEL -> {
                pressedMask = pressedMask and bit.inv()
                udpClientEngine.offerMask(pressedMask, flushImmediately = true)
            }
        }
        return true
    }

    private fun bitForViewId(id: Int): Int {
        return when (id) {
            R.id.btnUp -> ControlBits.DPAD_UP
            R.id.btnDown -> ControlBits.DPAD_DOWN
            R.id.btnLeft -> ControlBits.DPAD_LEFT
            R.id.btnRight -> ControlBits.DPAD_RIGHT
            R.id.btnA -> ControlBits.ACTION_A
            R.id.btnB -> ControlBits.ACTION_B
            R.id.btnHome -> ControlBits.ACTION_HOME
            R.id.btnMenu -> ControlBits.ACTION_MENU
            else -> 0
        }
    }
}
