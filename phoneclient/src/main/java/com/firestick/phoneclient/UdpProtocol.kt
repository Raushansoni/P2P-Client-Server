package com.firestick.phoneclient

object UdpProtocol {
    const val MAGIC: Int = 0x47
    const val VERSION: Int = 1

    const val TYPE_HELLO: Int = 1
    const val TYPE_HELLO_ACK: Int = 2
    const val TYPE_INPUT: Int = 3
    const val TYPE_HEARTBEAT: Int = 4

    const val PACKET_SIZE: Int = 13
    const val HEADER_MASK_OFFSET: Int = 12
}
