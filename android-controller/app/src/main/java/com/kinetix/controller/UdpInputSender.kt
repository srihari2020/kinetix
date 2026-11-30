package com.kinetix.controller.v2

import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * Ultra-low-latency binary UDP input & feedback transport (up to 240 Hz / ~4.16 ms).
 *
 * Uses a single high-priority TX thread that owns the [DatagramSocket], 1-byte wrapping
 * sequence counter, and a pre-allocated 17-byte [ByteBuffer] (zero GC in the hot loop).
 * Touch events wake the TX thread immediately via [LockSupport.unpark] for near-zero
 * event latency while maintaining continuous sync at [sendRateHz] (60 / 120 / 240 Hz).
 *
 * A companion RX thread on the same socket receives:
 * - 4-byte binary rumble packets (`0xFD`, playerId, largeMotor, smallMotor)
 * - 5-byte pong latency replies (`0xFE`, uint32 timestampMs)
 */
class UdpInputSender(
    private val serverIp: String,
    private val serverPort: Int,
    @Volatile var playerId: Int = 0
) {
    companion object {
        private const val TAG = "UdpInputSender"
        private const val INPUT_PACKET_SIZE = 17
        private const val PING_PACKET_SIZE = 5
        private const val RUMBLE_PACKET_SIZE = 4
        private const val PING_MAGIC: Byte = 0xFE.toByte()
        private const val RUMBLE_MAGIC: Byte = 0xFD.toByte()
    }

    @Volatile
    private var running = false
    private var txThread: Thread? = null
    private var rxThread: Thread? = null
    private var socket: DatagramSocket? = null
    private var sequence: Int = 0

    // Atomic state snapshot fields copied on updateState()
    private val stateLock = Any()
    private var lx = 0f
    private var ly = 0f
    private var rx = 0f
    private var ry = 0f
    private var lt = 0f
    private var rt = 0f
    private var buttonsBits = 0
    private var dpadCode: Byte = 0

    private val immediateRequested = AtomicBoolean(false)

    @Volatile
    var sendRateHz: Int = 240
        set(value) {
            field = value.coerceIn(30, 240)
        }

    var onRumbleReceived: ((largeMotor: Int, smallMotor: Int) -> Unit)? = null
    var onLatencyUpdated: ((latencyMs: Int) -> Unit)? = null
    var onRateMeasured: ((hz: Int) -> Unit)? = null

    fun start() {
        if (running) return
        running = true

        try {
            socket = DatagramSocket().apply {
                trafficClass = 0x10 // IPTOS_LOWDELAY
                sendBufferSize = 4096
                receiveBufferSize = 4096
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open UDP socket: ${e.message}")
            running = false
            return
        }

        txThread = Thread({ sendLoop() }, "udp-input-tx").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
            start()
        }

        rxThread = Thread({ receiveLoop() }, "udp-input-rx").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
            start()
        }

        Log.i(TAG, "UDP sender started → $serverIp:$serverPort @ ${sendRateHz}Hz (player $playerId)")
    }

    fun stop() {
        running = false
        txThread?.let { LockSupport.unpark(it) }
        txThread = null
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        rxThread = null
        Log.i(TAG, "UDP sender stopped")
    }

    /**
     * Update the controller state snapshot and optionally wake the TX thread
     * immediately for zero-delay touch transmission.
     */
    fun updateState(state: ControllerState, immediate: Boolean = true) {
        val bits = encodeButtons(state)
        val dpad = encodeDpad(state.dpad)
        synchronized(stateLock) {
            lx = state.lx
            ly = state.ly
            rx = state.rx
            ry = state.ry
            lt = state.lt
            rt = state.rt
            buttonsBits = bits
            dpadCode = dpad
        }
        if (immediate) {
            immediateRequested.set(true)
            txThread?.let { LockSupport.unpark(it) }
        }
    }

    private fun sendLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {}

        val sock = socket ?: return
        val address = try {
            InetAddress.getByName(serverIp)
        } catch (e: Exception) {
            Log.e(TAG, "Invalid server IP $serverIp: ${e.message}")
            return
        }

        // Pre-allocated buffers — zero allocation in the 240Hz loop
        val txBytes = ByteArray(INPUT_PACKET_SIZE)
        val txBuf = ByteBuffer.wrap(txBytes).order(ByteOrder.LITTLE_ENDIAN)
        val txPacket = DatagramPacket(txBytes, INPUT_PACKET_SIZE, address, serverPort)

        val pingBytes = ByteArray(PING_PACKET_SIZE)
        val pingBuf = ByteBuffer.wrap(pingBytes).order(ByteOrder.LITTLE_ENDIAN)
        val pingPacket = DatagramPacket(pingBytes, PING_PACKET_SIZE, address, serverPort)

        var lastPingAt = 0L
        var rateWindowStart = SystemClock.elapsedRealtime()
        var packetsInWindow = 0
        var nextDeadlineNanos = System.nanoTime()

        while (running) {
            val isImmediate = immediateRequested.getAndSet(false)
            val nowNanos = System.nanoTime()

            if (isImmediate || nowNanos >= nextDeadlineNanos) {
                packCurrentState(txBuf)
                try {
                    sock.send(txPacket)
                    packetsInWindow++
                } catch (e: Exception) {
                    if (running) Log.w(TAG, "UDP send failed: ${e.message}")
                }

                val intervalNanos = 1_000_000_000L / sendRateHz
                nextDeadlineNanos = if (isImmediate) {
                    nowNanos + intervalNanos
                } else {
                    val next = nextDeadlineNanos + intervalNanos
                    if (next < nowNanos - intervalNanos) nowNanos + intervalNanos else next
                }

                // Periodic 500ms RTT ping & measured rate calculation
                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastPingAt >= 500L) {
                    lastPingAt = nowMs
                    pingBuf.clear()
                    pingBuf.put(PING_MAGIC)
                    pingBuf.putInt((nowMs and 0xFFFFFFFFL).toInt())
                    try {
                        sock.send(pingPacket)
                    } catch (_: Exception) {}

                    val elapsedMs = nowMs - rateWindowStart
                    if (elapsedMs >= 1000L) {
                        val measuredHz = ((packetsInWindow * 1000L) / elapsedMs).toInt()
                        onRateMeasured?.invoke(measuredHz)
                        packetsInWindow = 0
                        rateWindowStart = nowMs
                    }
                }
            }

            val waitNanos = nextDeadlineNanos - System.nanoTime()
            if (waitNanos > 50_000L && !immediateRequested.get()) {
                LockSupport.parkNanos(waitNanos)
            }
        }
    }

    private fun receiveLoop() {
        val sock = socket ?: return
        val rxBytes = ByteArray(64)
        val rxPacket = DatagramPacket(rxBytes, rxBytes.size)
        val rxBuf = ByteBuffer.wrap(rxBytes).order(ByteOrder.LITTLE_ENDIAN)
        var smoothedRtt = -1f

        while (running) {
            try {
                sock.receive(rxPacket)
                val len = rxPacket.length
                if (len <= 0) continue

                val magic = rxBytes[0]
                if (magic == RUMBLE_MAGIC && len >= RUMBLE_PACKET_SIZE) {
                    val targetPlayer = rxBytes[1].toInt() and 0xFF
                    if (targetPlayer == playerId) {
                        val largeMotor = rxBytes[2].toInt() and 0xFF
                        val smallMotor = rxBytes[3].toInt() and 0xFF
                        onRumbleReceived?.invoke(largeMotor, smallMotor)
                    }
                } else if (magic == PING_MAGIC && len >= PING_PACKET_SIZE) {
                    rxBuf.position(1)
                    val sentTs = rxBuf.int.toLong() and 0xFFFFFFFFL
                    val nowTs = SystemClock.elapsedRealtime() and 0xFFFFFFFFL
                    val rtt = (nowTs - sentTs).coerceIn(0L, 999L).toFloat()
                    smoothedRtt = if (smoothedRtt < 0f) rtt else smoothedRtt * 0.6f + rtt * 0.4f
                    onLatencyUpdated?.invoke(smoothedRtt.toInt().coerceAtLeast(1))
                }
            } catch (e: Exception) {
                if (running) Log.w(TAG, "UDP receive error: ${e.message}")
            }
        }
    }

    private fun packCurrentState(buf: ByteBuffer) {
        val cLx: Float
        val cLy: Float
        val cRx: Float
        val cRy: Float
        val cLt: Float
        val cRt: Float
        val cBtns: Int
        val cDpad: Byte

        synchronized(stateLock) {
            cLx = lx; cLy = ly; cRx = rx; cRy = ry
            cLt = lt; cRt = rt; cBtns = buttonsBits; cDpad = dpadCode
        }

        buf.clear()
        buf.put(playerId.toByte())
        buf.put((sequence++ and 0xFF).toByte())
        buf.putShort(floatToI16(cLx))
        buf.putShort(floatToI16(cLy))
        buf.putShort(floatToI16(cRx))
        buf.putShort(floatToI16(cRy))
        buf.putShort(floatToU16(cLt))
        buf.putShort(floatToU16(cRt))
        buf.putShort(cBtns.toShort())
        buf.put(cDpad)
    }

    private fun floatToI16(v: Float): Short =
        (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

    private fun floatToU16(v: Float): Short =
        (v.coerceIn(0f, 1f) * 65535f).toInt().toShort()

    private fun encodeButtons(s: ControllerState): Int {
        var bits = 0
        if (s.a)      bits = bits or (1 shl 0)
        if (s.b)      bits = bits or (1 shl 1)
        if (s.x)      bits = bits or (1 shl 2)
        if (s.y)      bits = bits or (1 shl 3)
        if (s.lb)     bits = bits or (1 shl 4)
        if (s.rb)     bits = bits or (1 shl 5)
        if (s.start)  bits = bits or (1 shl 6)
        if (s.select) bits = bits or (1 shl 7)
        if (s.ls)     bits = bits or (1 shl 8)
        if (s.rs)     bits = bits or (1 shl 9)
        return bits
    }

    private fun encodeDpad(dpad: String): Byte {
        return when (dpad.lowercase()) {
            "none", "center" -> 0
            "up"             -> 1
            "down"           -> 2
            "left"           -> 3
            "right"          -> 4
            "up-left"        -> 5
            "up-right"       -> 6
            "down-left"      -> 7
            "down-right"     -> 8
            else             -> 0
        }.toByte()
    }
}
