package com.firestick.phoneclient

import android.os.Process
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException
import kotlin.random.Random
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.locks.LockSupport

class UdpClientEngine(
    private val port: Int,
    private val heartbeatMs: Long = 200L,
    private val onStatus: (String) -> Unit = {}
) {
    private companion object {
        const val SEND_ERROR_LOG_THROTTLE_MS = 1_500L
    }

    private val running = AtomicBoolean(false)
    private val dirty = AtomicBoolean(false)
    private val latestMask = AtomicInteger(ControlBits.HEARTBEAT)
    private val lastSentAt = AtomicLong(0L)
    private val acked = AtomicBoolean(false)
    private val sessionId = AtomicInteger(0)
    private val sequence = AtomicInteger(0)
    private val lastHelloAt = AtomicLong(0L)
    private val lastSendErrorAt = AtomicLong(0L)
    private val pendingMasks = ConcurrentLinkedQueue<Int>()

    private val payload = ByteArray(UdpProtocol.PACKET_SIZE)
    private val packet = DatagramPacket(payload, payload.size)
    private val inbound = ByteArray(UdpProtocol.PACKET_SIZE)
    private val inboundPacket = DatagramPacket(inbound, inbound.size)

    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var senderThread: Thread? = null

    @Volatile
    private var receiverThread: Thread? = null

    fun start(targetAddress: InetAddress) {
        stop()
        if (!running.compareAndSet(false, true)) {
            return
        }

        val targetPort = this@UdpClientEngine.port
        if (targetPort !in 1..65535) {
            running.set(false)
            onStatus("UDP start failed: invalid port $targetPort")
            return
        }

        val newSessionId = generateSessionId()
        sessionId.set(newSessionId)
        sequence.set(0)
        acked.set(false)
        lastHelloAt.set(0L)
        pendingMasks.clear()

        val localSocket = runCatching {
            DatagramSocket().apply {
                reuseAddress = false
                broadcast = false
                trafficClass = 0x10
                soTimeout = 300
                // Use engine port explicitly; DatagramSocket has its own `port` getter (-1 when unconnected).
                connect(targetAddress, targetPort)
            }
        }.getOrElse { error ->
            running.set(false)
            onStatus("UDP start failed: ${error.javaClass.simpleName}: ${error.message ?: "no message"}")
            return
        }
        socket = localSocket

        receiverThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            Thread.currentThread().priority = Thread.MAX_PRIORITY
            while (running.get()) {
                try {
                    inboundPacket.length = inbound.size
                    localSocket.receive(inboundPacket)
                    handleInboundPacket(inboundPacket.length)
                } catch (_: SocketException) {
                    if (!running.get()) return@Thread
                } catch (_: Throwable) {
                    if (!running.get()) return@Thread
                }
            }
        }, "UdpClientRx")

        receiverThread?.priority = Thread.MAX_PRIORITY
        receiverThread?.start()

        senderThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            Thread.currentThread().priority = Thread.MAX_PRIORITY
            lastSentAt.set(SystemClock.elapsedRealtime())
            while (running.get()) {
                val now = SystemClock.elapsedRealtime()
                val shouldSendHeartbeat = (now - lastSentAt.get()) >= heartbeatMs
                val shouldSendHello = !acked.get() && (now - lastHelloAt.get()) >= 300L
                val queuedMask = pendingMasks.poll()

                if (shouldSendHello) {
                    sendHello()
                    lastHelloAt.set(now)
                } else if (queuedMask != null && acked.get()) {
                    sendInput(queuedMask)
                } else if (dirty.getAndSet(false) && acked.get()) {
                    sendInput(latestMask.get())
                } else if (shouldSendHeartbeat) {
                    if (acked.get()) {
                        sendHeartbeat()
                    }
                } else {
                    LockSupport.parkNanos(1_000_000L)
                }
            }
        }, "UdpClientTx")

        senderThread?.priority = Thread.MAX_PRIORITY
        senderThread?.start()
        onStatus("UDP connecting to ${targetAddress.hostAddress}:$targetPort")
    }

    fun offerMask(mask: Int, flushImmediately: Boolean = false) {
        latestMask.set(mask and 0xFF)
        dirty.set(true)
        if (flushImmediately) {
            pendingMasks.offer(latestMask.get())
        }
    }

    fun stop() {
        running.set(false)
        senderThread?.interrupt()
        receiverThread?.interrupt()
        senderThread = null
        receiverThread = null
        runCatching { socket?.close() }
        socket = null
        acked.set(false)
        pendingMasks.clear()
    }

    private fun sendHello() {
        sendPacket(type = UdpProtocol.TYPE_HELLO, seq = 0, mask = 0)
    }

    private fun sendHeartbeat() {
        val seq = nextSequence()
        sendPacket(type = UdpProtocol.TYPE_HEARTBEAT, seq = seq, mask = ControlBits.HEARTBEAT)
    }

    private fun sendInput(mask: Int) {
        val seq = nextSequence()
        sendPacket(type = UdpProtocol.TYPE_INPUT, seq = seq, mask = mask)
    }

    private fun sendPacket(type: Int, seq: Int, mask: Int) {
        val activeSocket = socket ?: return
        payload[0] = UdpProtocol.MAGIC.toByte()
        payload[1] = UdpProtocol.VERSION.toByte()
        payload[2] = type.toByte()
        payload[3] = 0
        writeInt(payload, 4, sessionId.get())
        writeInt(payload, 8, seq)
        payload[UdpProtocol.HEADER_MASK_OFFSET] = (mask and 0xFF).toByte()
        packet.length = UdpProtocol.PACKET_SIZE
        runCatching {
            activeSocket.send(packet)
            lastSentAt.set(SystemClock.elapsedRealtime())
        }.onFailure { error ->
            val now = SystemClock.elapsedRealtime()
            val last = lastSendErrorAt.get()
            if (now - last >= SEND_ERROR_LOG_THROTTLE_MS && lastSendErrorAt.compareAndSet(last, now)) {
                onStatus("UDP send failed: ${error.javaClass.simpleName}: ${error.message ?: "no message"}")
            }
        }
    }

    private fun nextSequence(): Int {
        return sequence.incrementAndGet()
    }

    private fun handleInboundPacket(length: Int) {
        if (length < UdpProtocol.PACKET_SIZE) return
        if ((inbound[0].toInt() and 0xFF) != UdpProtocol.MAGIC) return
        if ((inbound[1].toInt() and 0xFF) != UdpProtocol.VERSION) return
        if ((inbound[2].toInt() and 0xFF) != UdpProtocol.TYPE_HELLO_ACK) return
        val inboundSession = readInt(inbound, 4)
        if (inboundSession != sessionId.get()) return
        if (acked.compareAndSet(false, true)) {
            onStatus("UDP session ready")
        }
    }

    private fun generateSessionId(): Int {
        var candidate = Random.nextInt()
        if (candidate == 0) {
            candidate = 1
        }
        return candidate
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
