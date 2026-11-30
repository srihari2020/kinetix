package com.kinetix.controller.v2

import android.util.Log
import com.google.gson.Gson
import okhttp3.*
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Lightweight WebSocket client for offline LAN pairing and fallback control.
 */
class WebSocketClient(
    private val serverUrl: String,
    private val listener: ConnectionListener
) {
    companion object {
        private const val TAG = "WebSocketClient"
        private const val CLOSE_NORMAL = 1000
        private val sharedClient = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(5, TimeUnit.SECONDS)
            .build()
    }

    interface ConnectionListener {
        fun onConnected()
        fun onDisconnected(reason: String)
        fun onError(error: String)
    }

    private val gson = Gson()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var reconnectTask: ScheduledFuture<*>? = null

    private var ws: WebSocket? = null
    @Volatile private var connected = false
    @Volatile private var shouldReconnect = false
    private var backoffMs = 1000L

    var onMessage: ((String) -> Unit)? = null

    fun connect() {
        shouldReconnect = true
        backoffMs = 1000L
        reconnectTask?.cancel(false)
        openSocket()
    }

    fun disconnect() {
        shouldReconnect = false
        reconnectTask?.cancel(false)
        reconnectTask = null
        ws?.close(CLOSE_NORMAL, "User disconnected")
        ws = null
        connected = false
    }

    fun sendState(state: ControllerState) {
        if (!connected) return
        ws?.send(gson.toJson(state))
    }

    fun sendRaw(json: String) {
        if (!connected) return
        ws?.send(json)
    }

    val isConnected: Boolean get() = connected

    private fun openSocket() {
        if (!shouldReconnect) return
        Log.i(TAG, "Attempting connection to $serverUrl")
        val request = Request.Builder().url(serverUrl).build()
        ws = sharedClient.newWebSocket(request, object : WebSocketListener() {

            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!shouldReconnect) {
                    webSocket.close(CLOSE_NORMAL, null)
                    return
                }
                Log.i(TAG, "Connected to $serverUrl")
                connected = true
                backoffMs = 1000L
                listener.onConnected()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                onMessage?.invoke(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                connected = false
                if (!shouldReconnect) return
                Log.e(TAG, "Connection failed: ${t.message}")
                listener.onError(t.message ?: "Unknown error")
                scheduleReconnect()
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(CLOSE_NORMAL, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                connected = false
                if (!shouldReconnect) return
                Log.i(TAG, "Connection closed: $reason")
                listener.onDisconnected(reason)
                scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (!shouldReconnect) return
        val delay = backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(8_000L)
        Log.i(TAG, "Reconnecting in ${delay}ms …")
        reconnectTask?.cancel(false)
        reconnectTask = scheduler.schedule({
            if (shouldReconnect) openSocket()
        }, delay, TimeUnit.MILLISECONDS)
    }
}
