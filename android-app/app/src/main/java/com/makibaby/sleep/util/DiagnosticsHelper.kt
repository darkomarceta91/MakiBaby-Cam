package com.makibaby.sleep.util

import android.Manifest
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import com.makibaby.sleep.data.local.MonitorSettings
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.util.concurrent.TimeUnit

enum class CheckStatus {
    PASS,
    WARN,
    FAIL
}

data class DiagnosticItem(
    val title: String,
    val status: CheckStatus,
    val detail: String
)

data class DiagnosticReport(
    val items: List<DiagnosticItem>,
    val readyForWifi: Boolean,
    val readyForCellular: Boolean
)

object DiagnosticsHelper {

    suspend fun runFullDiagnostics(
        context: Context,
        settings: MonitorSettings
    ): DiagnosticReport = withContext(Dispatchers.IO) {
        val items = mutableListOf<DiagnosticItem>()
        val store = SecureDeviceStore(context)

        // 1. Mreža uređaja
        val netType = EnvironmentSensors.getCurrentNetworkType(context)
        items += when (netType) {
            NetworkTransportType.WIFI -> DiagnosticItem("Mrežna veza telefona", CheckStatus.PASS, "Povezan preko Wi-Fi mreže.")
            NetworkTransportType.CELLULAR -> DiagnosticItem("Mrežna veza telefona", CheckStatus.PASS, "Povezan preko mobilnog interneta (4G/5G).")
            NetworkTransportType.OFFLINE -> DiagnosticItem("Mrežna veza telefona", CheckStatus.FAIL, "Telefon nema internet konekciju.")
        }

        // 2. Dozvole
        val camOk = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PermissionChecker.PERMISSION_GRANTED
        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PermissionChecker.PERMISSION_GRANTED
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PermissionChecker.PERMISSION_GRANTED
        } else true

        items += if (camOk && micOk && notifOk) {
            DiagnosticItem("Android dozvole", CheckStatus.PASS, "Kamera, mikrofon i obaveštenja su odobreni.")
        } else {
            DiagnosticItem(
                "Android dozvole",
                CheckStatus.WARN,
                "Pojedine dozvole nisu odobrene (očekivano ukoliko se uređaj koristi samo kao TV/monitor)."
            )
        }

        // 3. Optimizacija baterije
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)
        items += if (ignoringBattery) {
            DiagnosticItem("Pozadinski rad (baterija)", CheckStatus.PASS, "Aplikacija je izuzeta od Android Doze optimizacije.")
        } else {
            DiagnosticItem(
                "Pozadinski rad (baterija)",
                CheckStatus.WARN,
                "Optimizacija baterije je aktivna — na telefonu kamere preporučuje se izuzeće."
            )
        }

        // 4. Senzor temperature
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val hasTempSensor = sm.getDefaultSensor(Sensor.TYPE_AMBIENT_TEMPERATURE) != null
        items += DiagnosticItem(
            "Senzor temperature sobe",
            CheckStatus.WARN,
            if (hasTempSensor) "Uređaj ima ugrađen senzor temperature okoline."
            else "Telefon nema hardverski termometar — vrednost se ne prikazuje."
        )

        // 5. Remote /api/config & WebSocket Signalni Server
        val baseUrl = settings.resolveBackendBaseUrl()
        val remoteConfig = BackendConfigClient.fetchConfig(baseUrl)
        val effectiveWs = remoteConfig?.signalingWsUrl?.takeIf { it.isNotBlank() }
            ?: settings.effectiveSignalingUrl()

        items += if (remoteConfig != null) {
            DiagnosticItem(
                "Remote backend konfiguracija (/api/config)",
                CheckStatus.PASS,
                "Preuzeto sa $baseUrl · TURN: ${if (remoteConfig.turnConfigured) "aktivan" else "nije podešen"} · Cast: ${if (remoteConfig.castEnabled) "aktivan" else "isključen"}"
            )
        } else {
            DiagnosticItem(
                "Remote backend konfiguracija (/api/config)",
                CheckStatus.WARN,
                "Nije preuzeta remote konfiguracija (${baseUrl.ifBlank { "URL nije podešen" }})."
            )
        }

        val signalingOk: Boolean
        if (effectiveWs.isBlank()) {
            signalingOk = false
            items += DiagnosticItem(
                "WebSocket signalni server",
                CheckStatus.FAIL,
                "Adresa signalnog servera nije podešena."
            )
        } else {
            val sigResult = testWebSocketSignaling(effectiveWs)
            signalingOk = sigResult.first
            items += DiagnosticItem(
                "WebSocket signalni server",
                if (sigResult.first) CheckStatus.PASS else CheckStatus.FAIL,
                sigResult.second
            )
        }

        // 6. STUN Server test
        val stunOk = testIceCandidateType(
            context = context,
            iceServer = PeerConnection.IceServer.builder(settings.stunUrl.ifBlank { "stun:stun.l.google.com:19302" }).createIceServer(),
            relayOnly = false,
            expectedType = "srflx"
        )
        items += DiagnosticItem(
            "STUN server (otkrivanje IP-a)",
            if (stunOk) CheckStatus.PASS else CheckStatus.WARN,
            if (stunOk) "STUN uspešno otkriva javnu IP adresu uređaja."
            else "STUN nije vratio javnog kandidata."
        )

        // 7. Ephemeral TURN Relay test
        val (roomCode, authToken) = store.getOrCreateCameraCredentials()
        val iceServers = BackendConfigClient.fetchEphemeralIceServers(
            settings = settings,
            roomCode = roomCode,
            authToken = authToken,
            deviceId = store.getOrCreateDeviceId()
        )
        val relayServer = iceServers.firstOrNull { srv ->
            srv.urls.any { it.startsWith("turn:") || it.startsWith("turns:") }
        }
        val turnOk: Boolean
        if (relayServer == null) {
            turnOk = false
            items += DiagnosticItem(
                "TURN relay server (za 4G/5G)",
                CheckStatus.FAIL,
                "Ni server (/api/ice-credentials) ni lokalna Admin podešavanja ne vraćaju TURN server."
            )
        } else {
            turnOk = testIceCandidateType(
                context = context,
                iceServer = relayServer,
                relayOnly = true,
                expectedType = "relay"
            )
            items += DiagnosticItem(
                "TURN relay server (za 4G/5G)",
                if (turnOk) CheckStatus.PASS else CheckStatus.FAIL,
                if (turnOk) "TURN server je prihvatio kratkotrajne kredencijale i dodelio relay kanal."
                else "TURN server nije vratio relay kandidata."
            )
        }

        DiagnosticReport(
            items = items,
            readyForWifi = netType != NetworkTransportType.OFFLINE && signalingOk,
            readyForCellular = netType != NetworkTransportType.OFFLINE && signalingOk && turnOk
        )
    }

    private suspend fun testWebSocketSignaling(wsUrl: String): Pair<Boolean, String> {
        val result = CompletableDeferred<Pair<Boolean, String>>()
        val client = OkHttpClient.Builder()
            .connectTimeout(35, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .build()

        val startMs = System.currentTimeMillis()
        val request = try {
            Request.Builder().url(wsUrl).build()
        } catch (e: Exception) {
            return false to "Neispravan format URL-a: ${e.message}"
        }

        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "ping").toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val rtt = System.currentTimeMillis() - startMs
                if (text.contains("pong")) {
                    result.complete(true to "Signalni server je dostupan i odgovorio je za ${rtt} ms.")
                } else {
                    result.complete(true to "Signalni server je povezan (${rtt} ms).")
                }
                webSocket.close(1000, "Test završen")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                result.complete(false to "Povezivanje nije uspelo: ${t.localizedMessage ?: "Proverite URL i TLS"}")
            }
        })

        return withTimeoutOrNull(40000L) { result.await() } ?: run {
            socket.cancel()
            false to "Isteklo je vreme čekanja (timeout) za signalni server."
        }
    }

    private suspend fun testIceCandidateType(
        context: Context,
        iceServer: PeerConnection.IceServer,
        relayOnly: Boolean,
        expectedType: String
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val config = PeerConnection.RTCConfiguration(listOf(iceServer)).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = if (relayOnly) {
                PeerConnection.IceTransportsType.RELAY
            } else {
                PeerConnection.IceTransportsType.ALL
            }
        }

        val pc = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                if (candidate.sdp.contains("typ $expectedType")) {
                    deferred.complete(true)
                }
            }

            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                if (state == PeerConnection.IceGatheringState.COMPLETE && !deferred.isCompleted) {
                    deferred.complete(false)
                }
            }

            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(p0: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onAddStream(p0: MediaStream?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onDataChannel(p0: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) {}
        }) ?: run {
            factory.dispose()
            return false
        }

        pc.createDataChannel("diag", DataChannel.Init())
        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {
                pc.setLocalDescription(object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) {}
                    override fun onSetSuccess() {}
                    override fun onCreateFailure(p0: String?) {}
                    override fun onSetFailure(p0: String?) {}
                }, desc)
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(p0: String?) { deferred.complete(false) }
            override fun onSetFailure(p0: String?) {}
        }, MediaConstraints())

        val ok = withTimeoutOrNull(5500L) { deferred.await() } ?: false
        pc.close()
        factory.dispose()
        return ok
    }
}
