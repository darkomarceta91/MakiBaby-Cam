package com.makibaby.sleep.signaling

import android.util.Log
import com.makibaby.sleep.util.DeviceRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class SignalingStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING
}

class SignalingClient(
    private val scope: CoroutineScope
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(35, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var manualDisconnect = false
    private var attemptCount = 0

    private var currentUrl: String = ""
    private var joinPayload: JSONObject? = null

    private val _status = MutableStateFlow(SignalingStatus.DISCONNECTED)
    val status = _status.asStateFlow()

    private val _events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 64)
    val events = _events.asSharedFlow()

    fun connect(
        signalingUrl: String,
        roomCode: String,
        authToken: String,
        role: DeviceRole,
        peerId: String,
        deviceId: String,
        deviceSecret: String,
        isTv: Boolean,
        deviceName: String
    ) {
        if (signalingUrl.isBlank()) return
        manualDisconnect = false
        currentUrl = signalingUrl
        joinPayload = JSONObject().apply {
            put("type", "join")
            put("roomCode", roomCode)
            put("authToken", authToken)
            put("role", role.wireValue)
            put("peerId", peerId)
            put("deviceId", deviceId)
            put("deviceSecret", deviceSecret)
            put("capabilities", JSONObject().put("isTv", isTv))
            put("deviceName", deviceName)
        }
        openSocket()
    }

    private fun openSocket() {
        if (currentUrl.isBlank()) return
        webSocket?.cancel()
        _status.value = if (attemptCount > 0) SignalingStatus.RECONNECTING else SignalingStatus.CONNECTING

        val request = Request.Builder().url(currentUrl).build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                attemptCount = 0
                _status.value = SignalingStatus.CONNECTED
                joinPayload?.let { webSocket.send(it.toString()) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    _events.tryEmit(json)
                } catch (e: Exception) {
                    Log.w("SignalingClient", "Neispravna JSON poruka: ${e.message}")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (code == 4003) {
                    manualDisconnect = true
                    _status.value = SignalingStatus.DISCONNECTED
                    _events.tryEmit(
                        JSONObject()
                            .put("type", "device-revoked")
                            .put("message", "Pristup ovom uređaju je uklonjen.")
                    )
                    return
                }
                if (!manualDisconnect) scheduleReconnect()
                else _status.value = SignalingStatus.DISCONNECTED
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!manualDisconnect) scheduleReconnect()
                else _status.value = SignalingStatus.DISCONNECTED
            }
        })
    }

    fun send(payload: JSONObject) {
        webSocket?.send(payload.toString())
    }

    fun triggerImmediateReconnect() {
        if (manualDisconnect || currentUrl.isBlank()) return
        reconnectJob?.cancel()
        attemptCount = 0
        openSocket()
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        _status.value = SignalingStatus.RECONNECTING
        reconnectJob = scope.launch(Dispatchers.IO) {
            val delayMs = (1000L shl attemptCount.coerceAtMost(4)).coerceAtMost(15000L)
            attemptCount++
            delay(delayMs)
            if (!manualDisconnect) {
                openSocket()
            }
        }
    }

    fun disconnect() {
        manualDisconnect = true
        reconnectJob?.cancel()
        webSocket?.close(1000, "Korisnik prekinuo vezu")
        webSocket = null
        _status.value = SignalingStatus.DISCONNECTED
    }
}
