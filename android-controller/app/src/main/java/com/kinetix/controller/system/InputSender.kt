package com.kinetix.controller.v2.system

import com.kinetix.controller.v2.ControllerState
import com.kinetix.controller.v2.UdpInputSender
import com.kinetix.controller.v2.WebSocketClient

/**
 * Dispatches controller state to the primary binary UDP transport (or WS fallback).
 */
class InputSender(
    private val udpSender: UdpInputSender?,
    private val wsClient: WebSocketClient?
) {
    fun send(state: ControllerState, immediate: Boolean = true) {
        val udp = udpSender
        if (udp != null) {
            udp.updateState(state, immediate = immediate)
            return
        }
        if (wsClient?.isConnected == true) {
            wsClient.sendState(state)
        }
    }
}
