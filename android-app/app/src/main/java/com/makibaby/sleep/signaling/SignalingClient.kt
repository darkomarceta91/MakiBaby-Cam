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
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

enum class SignalingStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    CONNECTION_LOST,
    SERVER_UNAVAILABLE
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
    private var hasEverConnected = false
    private var outageNotifiedThisDisconnect = false

    private var currentUrl: String = ""
    private var joinPayload: JSONObject? = null

    private val _status = MutableStateFlow(SignalingStatus.DISCONNECTED)
    val status = _status.asStateFlow()

    private val _lastConnectedAtMillis = MutableStateFlow<Long?>(null)
    val lastConnectedAtMillis = _lastConnectedAtMillis.asStateFlow()

    private val _reconnectAttempt = MutableStateFlow(0)
    val reconnectAttempt = _reconnectAttempt.asStateFlow()

    private val _lastErrorMessage = MutableStateFlow<String?>(null)
    val lastErrorMessage = _lastErrorMessage.asStateFlow()

    private val _events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 64)
    val events = _events.asSharedFlow()

    fun connect(
        signalingUrl: String,
        roomId: String,
        roomName: String,
        role: DeviceRole,
        peerId: String,
        deviceId: String,
        deviceSecret: String,
        isTv: Boolean,
        deviceName: String,
        deviceType: String = if (isTv) "ANDROID_TV" else if (role == DeviceRole.CAMERA) "CAMERA_DEVICE" else "ANDROID_PHONE"
    ) {
        if (signalingUrl.isBlank()) return
        reconnectJob?.cancel()
        manualDisconnect = false
        attemptCount = 0
        hasEverConnected = false
        outageNotifiedThisDisconnect = false
        _reconnectAttempt.value = 0
        _lastErrorMessage.value = null
        currentUrl = signalingUrl
        joinPayload = JSONObject().apply {
            put("type", "join")
            if (roomId.isNotBlank()) put("roomId", roomId)
            put("roomName", roomName)
            put("role", role.wireValue)
            put("peerId", peerId)
            put("deviceId", deviceId)
            put("deviceSecret", deviceSecret)
            put("capabilities", JSONObject().put("isTv", isTv))
            put("deviceName", deviceName)
            put("deviceType", deviceType)
        }
        openSocket()
    }

    fun updateJoinRoomName(roomId: String, roomName: String) {
        joinPayload?.let { payload ->
            if (roomId.isNotBlank()) payload.put("roomId", roomId)
            payload.put("roomName", roomName)
        }
    }

    private fun openSocket() {
        if (currentUrl.isBlank() || manualDisconnect) return
        webSocket?.cancel()
        _status.value = if (attemptCount > 0) SignalingStatus.RECONNECTING else SignalingStatus.CONNECTING

        val request = try {
            Request.Builder().url(currentUrl).build()
        } catch (e: Exception) {
            _status.value = SignalingStatus.CONNECTION_LOST
            _lastErrorMessage.value = "Neispravna adresa servera."
            return
        }

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val wasReconnect = hasEverConnected || attemptCount > 0 || outageNotifiedThisDisconnect
                attemptCount = 0
                hasEverConnected = true
                outageNotifiedThisDisconnect = false
                _reconnectAttempt.value = 0
                _lastErrorMessage.value = null
                _lastConnectedAtMillis.value = System.currentTimeMillis()
                _status.value = SignalingStatus.CONNECTED
                joinPayload?.let { webSocket.send(it.toString()) }
                if (wasReconnect) {
                    _events.tryEmit(
                        JSONObject()
                            .put("type", "signaling-restored")
                            .put("timestamp", System.currentTimeMillis())
                    )
                }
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
                when (code) {
                    4003 -> {
                        manualDisconnect = true
                        _status.value = SignalingStatus.DISCONNECTED
                        _events.tryEmit(
                            JSONObject()
                                .put("type", "device-revoked")
                                .put("message", "Vlasnik sobe je uklonio pristup ovom uređaju.")
                        )
                        return
                    }
                    4004 -> {
                        manualDisconnect = true
                        _status.value = SignalingStatus.DISCONNECTED
                        _events.tryEmit(
                            JSONObject()
                                .put("type", "device-blocked")
                                .put("message", "Ovaj uređaj je blokiran od strane vlasnika sobe.")
                        )
                        return
                    }
                    4005 -> {
                        manualDisconnect = true
                        _status.value = SignalingStatus.DISCONNECTED
                        _events.tryEmit(
                            JSONObject()
                                .put("type", "access-rejected")
                                .put("message", "Vlasnik sobe je odbio zahtev za pristup.")
                        )
                        return
                    }
                }
                if (!manualDisconnect) scheduleReconnect(serverUnavailable = false, reason = null)
                else _status.value = SignalingStatus.DISCONNECTED
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (manualDisconnect) {
                    _status.value = SignalingStatus.DISCONNECTED
                    return
                }
                val code = response?.code ?: 0
                val isServerBootingOr5xx = code in 500..599 || t is SocketTimeoutException
                val isOfflineOrDns = t is UnknownHostException
                val message = when {
                    code in 500..599 -> "Server se privremeno pokreće (HTTP $code). Pokušavam ponovo..."
                    t is SocketTimeoutException -> "Server se budi iz režima mirovanja. Sačekajte..."
                    isOfflineOrDns -> "Nema pristupa mreži. Čekam povratak interneta..."
                    else -> t.localizedMessage ?: "Veza sa serverom je prekinuta."
                }
                _lastErrorMessage.value = message
                scheduleReconnect(serverUnavailable = isServerBootingOr5xx, reason = message)
            }
        })
    }

    fun send(payload: JSONObject): Boolean {
        return webSocket?.send(payload.toString()) == true
    }

    fun triggerImmediateReconnect() {
        if (manualDisconnect || currentUrl.isBlank()) return
        reconnectJob?.cancel()
        attemptCount = 0
        _reconnectAttempt.value = 0
        _lastErrorMessage.value = null
        openSocket()
    }

    private fun scheduleReconnect(serverUnavailable: Boolean, reason: String?) {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch(Dispatchers.IO) {
            attemptCount++
            _reconnectAttempt.value = attemptCount

            // Posle 8 brzih/srednjih pokušaja (~95s), prelazimo u CONNECTION_LOST / SERVER_UNAVAILABLE
            // sa retkim proverama kako ne bismo trošili bateriju u beskonačnoj petlji.
            if (attemptCount > 8) {
                _status.value = if (serverUnavailable) {
                    SignalingStatus.SERVER_UNAVAILABLE
                } else {
                    SignalingStatus.CONNECTION_LOST
                }
                if (!outageNotifiedThisDisconnect) {
                    outageNotifiedThisDisconnect = true
                    _events.tryEmit(
                        JSONObject()
                            .put("type", "signaling-lost")
                            .put("serverUnavailable", serverUnavailable)
                            .put("message", reason ?: "Veza je prekinuta.")
                    )
                }
                // Najviše 3 spora pokušaja na svakih 45s (za slučaj da se Render server probudi)
                if (attemptCount <= 11 && !manualDisconnect) {
                    delay(45_000L)
                    if (!manualDisconnect) openSocket()
                }
                return@launch
            }

            _status.value = if (serverUnavailable && attemptCount >= 2) {
                SignalingStatus.SERVER_UNAVAILABLE
            } else {
                SignalingStatus.RECONNECTING
            }

            val baseDelayMs = when (attemptCount) {
                1 -> 1_200L
                2 -> 2_500L
                3 -> 4_500L
                4 -> 8_000L
                5 -> 12_000L
                else -> 18_000L
            }
            val jitterMs = (System.currentTimeMillis() % 600L)
            delay(baseDelayMs + jitterMs)
            if (!manualDisconnect) {
                openSocket()
            }
        }
    }

    fun disconnect() {
        manualDisconnect = true
        reconnectJob?.cancel()
        attemptCount = 0
        outageNotifiedThisDisconnect = false
        _reconnectAttempt.value = 0
        webSocket?.close(1000, "Korisnik prekinuo vezu")
        webSocket = null
        _status.value = SignalingStatus.DISCONNECTED
    }
}
