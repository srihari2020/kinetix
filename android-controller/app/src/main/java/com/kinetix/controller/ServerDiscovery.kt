package com.kinetix.controller.v2

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException
import java.net.SocketTimeoutException

/**
 * Discovers Kinetix servers on the offline LAN or Mobile Hotspot via UDP broadcasts.
 *
 * The PC server broadcasts `KINETIX_SERVER:<ip>:<ws_port>:<udp_port>` on port 5742.
 */
class ServerDiscovery(
    private val context: Context,
    private val listener: DiscoveryListener
) {
    companion object {
        private const val TAG = "ServerDiscovery"
        private const val DISCOVERY_PORT = 5742
        private const val BUFFER_SIZE = 256
        private const val TIMEOUT_MS = 2000
    }

    data class ServerInfo(
        val ip: String,
        val wsPort: Int,
        val udpPort: Int,
        val displayName: String = "Kinetix-PC ($ip)"
    )

    interface DiscoveryListener {
        fun onServerFound(server: ServerInfo)
        fun onDiscoveryFinished()
        fun onDiscoveryError(error: String)
    }

    @Volatile
    private var scanning = false
    private var thread: Thread? = null
    @Volatile
    private var activeSocket: DatagramSocket? = null

    fun startScan() {
        if (scanning) return
        scanning = true
        thread = Thread({ scan() }, "server-discovery").apply {
            isDaemon = true
            start()
        }
    }

    fun stopScan() {
        scanning = false
        try { activeSocket?.close() } catch (_: Exception) {}
        activeSocket = null
        thread?.interrupt()
        thread = null
    }

    private fun scan() {
        var socket: DatagramSocket? = null
        val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifiMgr?.createMulticastLock("kinetix_discovery")?.apply {
            setReferenceCounted(true)
            try { acquire() } catch (_: Exception) {}
        }

        try {
            socket = DatagramSocket(DISCOVERY_PORT, InetAddress.getByName("0.0.0.0")).apply {
                broadcast = true
                soTimeout = TIMEOUT_MS
                reuseAddress = true
            }
            activeSocket = socket

            Log.i(TAG, "Listening for offline LAN/Hotspot broadcasts on port $DISCOVERY_PORT")

            val seen = mutableSetOf<String>()
            val deadline = System.currentTimeMillis() + 8000L

            while (scanning && System.currentTimeMillis() < deadline) {
                try {
                    val buf = ByteArray(BUFFER_SIZE)
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)

                    val message = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    if (message.startsWith("KINETIX_SERVER:")) {
                        val parts = message.removePrefix("KINETIX_SERVER:").split(":")
                        if (parts.size >= 3) {
                            val ip = parts[0]
                            val wsPort = parts[1].toIntOrNull() ?: 8765
                            val udpPort = parts[2].toIntOrNull() ?: 5743

                            if (ip !in seen) {
                                seen.add(ip)
                                listener.onServerFound(ServerInfo(ip, wsPort, udpPort))
                            }
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    // Continue until scan deadline
                } catch (e: SocketException) {
                    if (scanning) throw e else break
                }
            }
        } catch (e: Exception) {
            if (scanning) {
                Log.e(TAG, "Discovery error: ${e.message}")
                listener.onDiscoveryError(e.message ?: "Unknown error")
            }
        } finally {
            try { socket?.close() } catch (_: Exception) {}
            activeSocket = null
            try { if (lock?.isHeld == true) lock.release() } catch (_: Exception) {}
            scanning = false
            listener.onDiscoveryFinished()
        }
    }
}
