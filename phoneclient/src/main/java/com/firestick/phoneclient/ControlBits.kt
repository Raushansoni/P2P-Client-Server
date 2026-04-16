package com.firestick.phoneclient

object ControlBits {
    const val HEARTBEAT: Int = 0x00
    const val DPAD_UP: Int = 0b00000001
    const val DPAD_DOWN: Int = 0b00000010
    const val DPAD_LEFT: Int = 0b00000100
    const val DPAD_RIGHT: Int = 0b00001000
    const val ACTION_A: Int = 0b00010000
    const val ACTION_B: Int = 0b00100000
    const val ACTION_HOME: Int = 0b01000000
    const val ACTION_MENU: Int = 0b10000000
}
