package com.firestick.fireserver

import android.os.Process
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class UdpServerEngine(
    private val port: Int,
    private val onMask: (Int) -> Unit,
    private val onStatus: (String) -> Unit = {}
) {
    private companion object {
        const val CONNECTION_TIMEOUT_MS = 1200L
        const val MIN_PORT = 1
        const val MAX_PORT = 65535
    }

    private val running = AtomicBoolean(false)

    private val payload = ByteArray(UdpProtocol.PACKET_SIZE)
    private val packet = DatagramPacket(payload, payload.size)
    private val ackPayload = ByteArray(UdpProtocol.PACKET_SIZE)
    private val ackPacket = DatagramPacket(ackPayload, ackPayload.size)
    private val activeSessionId = AtomicInteger(0)
    private val lastSequence = AtomicInteger(0)
    private val lastPacketAt = AtomicLong(0L)

    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var thread: Thread? = null

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true

        if (port !in MIN_PORT..MAX_PORT) {
            running.set(false)
            onStatus("Invalid UDP port: $port")
            return false
        }

        val localSocket = try {
            DatagramSocket(port).apply {
                reuseAddress = true
                soTimeout = 250
            }
        } catch (throwable: Throwable) {
            running.set(false)
            onStatus("UDP receiver failed to bind on :$port (${throwable.javaClass.simpleName}: ${throwable.message ?: "no message"})")
            return false
        }
        socket = localSocket
        onStatus("UDP receiver listening on :$port")

        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            Thread.currentThread().priority = Thread.MAX_PRIORITY
            while (running.get()) {
                try {
                    packet.length = payload.size
                    localSocket.receive(packet)
                    handlePacket(localSocket)
                } catch (_: SocketTimeoutException) {
                    enforceLivenessTimeout()
                } catch (_: Throwable) {
                    if (!running.get()) return@Thread
                }
            }
        }, "UdpServerEngine")

        thread?.priority = Thread.MAX_PRIORITY
        thread?.start()
        return true
    }

    fun stop() {
        running.set(false)
        thread?.interrupt()
        thread = null
        runCatching { socket?.close() }
        socket = null
        activeSessionId.set(0)
        lastSequence.set(0)
        lastPacketAt.set(0L)
    }

    private fun handlePacket(localSocket: DatagramSocket) {
        if (packet.length < UdpProtocol.PACKET_SIZE) return
        if ((payload[0].toInt() and 0xFF) != UdpProtocol.MAGIC) return
        if ((payload[1].toInt() and 0xFF) != UdpProtocol.VERSION) return

        val type = payload[2].toInt() and 0xFF
        val session = readInt(payload, 4)
        val sequence = readInt(payload, 8)
        val mask = payload[UdpProtocol.HEADER_MASK_OFFSET].toInt() and 0xFF

        when (type) {
            UdpProtocol.TYPE_HELLO -> {
                activeSessionId.set(session)
                lastSequence.set(0)
                lastPacketAt.set(android.os.SystemClock.elapsedRealtime())
                sendHelloAck(localSocket, session, packet.address, packet.port)
                onStatus("Controller session established from ${packet.address.hostAddress}:${packet.port}")
            }

            UdpProtocol.TYPE_INPUT,
            UdpProtocol.TYPE_HEARTBEAT -> {
                if (activeSessionId.get() == 0) {
                    activeSessionId.set(session)
                    lastSequence.set(0)
                    onStatus("Controller session resumed from ${packet.address.hostAddress}:${packet.port}")
                }
                if (session != activeSessionId.get()) {
                    return
                }
                if (sequence <= lastSequence.get()) {
                    return
                }
                lastSequence.set(sequence)
                lastPacketAt.set(android.os.SystemClock.elapsedRealtime())
                if (type == UdpProtocol.TYPE_INPUT) {
                    onMask(mask)
                }
            }
        }
    }

    private fun sendHelloAck(
        localSocket: DatagramSocket,
        session: Int,
        address: java.net.InetAddress,
        port: Int
    ) {
        ackPayload[0] = UdpProtocol.MAGIC.toByte()
        ackPayload[1] = UdpProtocol.VERSION.toByte()
        ackPayload[2] = UdpProtocol.TYPE_HELLO_ACK.toByte()
        ackPayload[3] = 0
        writeInt(ackPayload, 4, session)
        writeInt(ackPayload, 8, 0)
        ackPayload[UdpProtocol.HEADER_MASK_OFFSET] = 0
        ackPacket.address = address
        ackPacket.port = port
        ackPacket.length = UdpProtocol.PACKET_SIZE
        runCatching { localSocket.send(ackPacket) }
    }

    private fun enforceLivenessTimeout() {
        val session = activeSessionId.get()
        if (session == 0) return
        val age = android.os.SystemClock.elapsedRealtime() - lastPacketAt.get()
        if (age >= CONNECTION_TIMEOUT_MS) {
            activeSessionId.set(0)
            lastSequence.set(0)
            onStatus("Controller session timed out")
        }
    }

    private fun writeInt(buffer: ByteArray, offset: Int, value: Int) {
        buffer[offset] = (value ushr 24).toByte()
        buffer[offset + 1] = (value ushr 16).toByte()
        buffer[offset + 2] = (value ushr 8).toByte()
        buffer[offset + 3] = value.toByte()
    }

    private fun readInt(buffer: ByteArray, offset: Int): Int {
        return ((buffer[offset].toInt() and 0xFF) shl 24) or
            ((buffer[offset + 1].toInt() and 0xFF) shl 16) or
            ((buffer[offset + 2].toInt() and 0xFF) shl 8) or
            (buffer[offset + 3].toInt() and 0xFF)
    }
}
