package com.makibaby.sleep.util

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.makibaby.sleep.data.local.MonitorSettings
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.service.ParentCameraTelemetry
import com.makibaby.sleep.webrtc.WebRtcConnectionRoute
import com.makibaby.sleep.webrtc.WebRtcStatsSnapshot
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
import org.webrtc.Camera2Enumerator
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

enum class DiagnosticFixAction {
    NONE,
    REQUEST_PERMISSIONS,
    OPEN_BATTERY_SETTINGS,
    OPEN_NOTIFICATION_SETTINGS,
    OPEN_SERVER_SETTINGS
}

data class DiagnosticItem(
    val title: String,
    val status: CheckStatus,
    val detail: String,
    val fixHint: String? = null,
    val fixAction: DiagnosticFixAction = DiagnosticFixAction.NONE
)

data class DiagnosticReport(
    val items: List<DiagnosticItem>,
    val readyForWifi: Boolean,
    val readyForCellular: Boolean
)

object DiagnosticsHelper {

    suspend fun runFullDiagnostics(
        context: Context,
        settings: MonitorSettings,
        liveCameraTelemetry: ParentCameraTelemetry? = null,
        liveWebRtcStats: WebRtcStatsSnapshot? = null,
        hasLiveVideoTrack: Boolean = false
    ): DiagnosticReport = withContext(Dispatchers.IO) {
        val items = mutableListOf<DiagnosticItem>()
        val store = SecureDeviceStore(context)
        val isTv = DeviceRoleDetector.isTvDevice(context)

        // 1. Internet konekcija telefona
        val netType = EnvironmentSensors.getCurrentNetworkType(context)
        items += when (netType) {
            NetworkTransportType.WIFI -> DiagnosticItem("Internet konekcija", CheckStatus.PASS, "Uređaj je povezan preko Wi-Fi mreže.")
            NetworkTransportType.CELLULAR -> DiagnosticItem("Internet konekcija", CheckStatus.PASS, "Uređaj je povezan preko mobilnog interneta (4G/5G).")
            NetworkTransportType.OFFLINE -> DiagnosticItem(
                "Internet konekcija",
                CheckStatus.FAIL,
                "Telefon nema internet konekciju.",
                fixHint = "Uključite Wi-Fi ili mobilne podatke pre spavanja."
            )
        }

        // 2. Kamera (realna provera hardvera + dozvole)
        if (!isTv) {
            val hasCamFeature = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
            val camPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            if (!hasCamFeature) {
                items += DiagnosticItem("Kamera uređaja", CheckStatus.FAIL, "Ovaj uređaj nema detektovan hardver kamere.")
            } else if (!camPerm) {
                items += DiagnosticItem(
                    "Kamera uređaja",
                    CheckStatus.FAIL,
                    "Dozvola za kameru nije odobrena.",
                    fixHint = "Dodirnite dugme ispod i odobrite pristup kameri.",
                    fixAction = DiagnosticFixAction.REQUEST_PERMISSIONS
                )
            } else {
                val camCount = runCatching { Camera2Enumerator(context).deviceNames.size }.getOrDefault(0)
                items += if (camCount > 0) {
                    DiagnosticItem("Kamera uređaja", CheckStatus.PASS, "Pronađeno kamera: $camCount · Dozvola odobrena.")
                } else {
                    DiagnosticItem("Kamera uređaja", CheckStatus.FAIL, "Camera2 API ne vidi dostupnu kameru.")
                }
            }

            // 3. Mikrofon (dozvola + stvarni test AudioRecord otvaranja ako nije trenutno zauzet)
            val micPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (!micPerm) {
                items += DiagnosticItem(
                    "Mikrofon",
                    CheckStatus.FAIL,
                    "Dozvola za mikrofon nije odobrena.",
                    fixHint = "Odobrite pristup mikrofonu da biste čuli ili pričali sa bebom.",
                    fixAction = DiagnosticFixAction.REQUEST_PERMISSIONS
                )
            } else {
                val micProbe = probeLocalMicrophone()
                items += if (micProbe) {
                    DiagnosticItem("Mikrofon", CheckStatus.PASS, "Mikrofon je dostupan i uspešno prima lokalni audio ulaz.")
                } else {
                    DiagnosticItem(
                        "Mikrofon",
                        CheckStatus.WARN,
                        "Mikrofon je trenutno zauzet (npr. aktivan nadzor ili poziv) ili nije uspeo kratki probni upis."
                    )
                }
            }
        }

        // 4. Obaveštenja i Režim Ne uznemiravaj (DND)
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val dndActive = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN

        items += when {
            !notifOk -> DiagnosticItem(
                "Dozvola za obaveštenja",
                CheckStatus.FAIL,
                "Obaveštenja za pozadinski rad i alarme su blokirana.",
                fixHint = "Omogućite obaveštenja za MakiBaby Sleep u podešavanjima sistema.",
                fixAction = DiagnosticFixAction.OPEN_NOTIFICATION_SETTINGS
            )
            dndActive -> DiagnosticItem(
                "Obaveštenja i Ne uznemiravaj",
                CheckStatus.WARN,
                "Dozvola je aktivna, ali je uključen režim „Ne uznemiravaj” (DND) koji može utišati alarme.",
                fixHint = "Proverite izuzetke u Ne uznemiravaj ili isključite DND za noćni nadzor.",
                fixAction = DiagnosticFixAction.OPEN_NOTIFICATION_SETTINGS
            )
            else -> DiagnosticItem(
                "Obaveštenja i Ne uznemiravaj",
                CheckStatus.PASS,
                "Obaveštenja su omogućena, zvuk/vibracija nisu prigušeni DND režimom."
            )
        }

        // 5. Pozadinski rad, baterija i štednja energije na ovom telefonu
        if (!isTv) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val ignoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)
            val localBattery = EnvironmentSensors.getBatteryPercentage(context)
            val localPowerSave = EnvironmentSensors.isPowerSaveMode(context)
            items += when {
                !ignoringBattery -> DiagnosticItem(
                    "Pozadinski rad i baterija telefona",
                    CheckStatus.WARN,
                    "Baterija: $localBattery% · Android optimizacija baterije je uključena (može prekinuti zvuk ili kameru kada je ekran ugašen).",
                    fixHint = "Izuzmite aplikaciju od optimizacije baterije.",
                    fixAction = DiagnosticFixAction.OPEN_BATTERY_SETTINGS
                )
                localPowerSave -> DiagnosticItem(
                    "Pozadinski rad i baterija telefona",
                    CheckStatus.WARN,
                    "Baterija: $localBattery% · Na telefonu je uključen sistemski Battery Saver koji može ograničiti pozadinski rad.",
                    fixHint = "Povežite telefon na punjač za noćni rad."
                )
                else -> DiagnosticItem(
                    "Pozadinski rad i baterija telefona",
                    CheckStatus.PASS,
                    "Baterija: $localBattery% · Aplikacija je izuzeta od Android optimizacije baterije."
                )
            }
        }

        // 6. Render backend (/api/config) & WebSocket signalni server
        val baseUrl = settings.resolveBackendBaseUrl()
        val remoteConfig = BackendConfigClient.fetchConfig(baseUrl)
        val effectiveWs = remoteConfig?.signalingWsUrl?.takeIf { it.isNotBlank() }
            ?: settings.effectiveSignalingUrl()

        items += if (remoteConfig != null) {
            DiagnosticItem(
                "Backend server (/api/config)",
                CheckStatus.PASS,
                "Server je dostupan ($baseUrl) · TURN: ${if (remoteConfig.turnConfigured) "aktivan" else "nije podešen"}."
            )
        } else {
            DiagnosticItem(
                "Backend server (/api/config)",
                CheckStatus.WARN,
                "Server nije odmah odgovorio (${baseUrl.ifBlank { "URL nije podešen" }}) — možda se budi iz stanja mirovanja.",
                fixHint = "Sačekajte 15–30 sekundi i ponovite test.",
                fixAction = DiagnosticFixAction.OPEN_SERVER_SETTINGS
            )
        }

        val signalingOk: Boolean
        if (effectiveWs.isBlank()) {
            signalingOk = false
            items += DiagnosticItem(
                "WebSocket signalni server",
                CheckStatus.FAIL,
                "Adresa signalnog servera nije podešena.",
                fixAction = DiagnosticFixAction.OPEN_SERVER_SETTINGS
            )
        } else {
            val sigResult = testWebSocketSignaling(effectiveWs)
            signalingOk = sigResult.first
            items += DiagnosticItem(
                "WebSocket signalni server",
                if (sigResult.first) CheckStatus.PASS else CheckStatus.FAIL,
                sigResult.second,
                fixHint = if (!sigResult.first) "Proverite internet ili sačekajte da se Render server pokrene." else null
            )
        }

        // 7. STUN i TURN relay (WebRTC dohvatljivost)
        val stunOk = testIceCandidateType(
            context = context,
            iceServer = PeerConnection.IceServer.builder(settings.stunUrl.ifBlank { "stun:stun.l.google.com:19302" }).createIceServer(),
            relayOnly = false,
            expectedType = "srflx"
        )
        items += DiagnosticItem(
            "STUN server (lokalna i Wi-Fi veza)",
            if (stunOk) CheckStatus.PASS else CheckStatus.WARN,
            if (stunOk) "STUN uspešno otkriva mrežnu rutu." else "STUN nije vratio javnog kandidata."
        )

        val existingRoom = store.getExistingCameraRoomOrNull()
        val iceServers = BackendConfigClient.fetchEphemeralIceServers(
            settings = settings,
            roomId = existingRoom?.roomId.orEmpty(),
            roomName = existingRoom?.roomName.orEmpty(),
            deviceId = store.getOrCreateDeviceId(),
            deviceSecret = store.getOrCreateDeviceSecret()
        )
        val relayServer = iceServers.firstOrNull { srv ->
            srv.urls.any { it.startsWith("turn:") || it.startsWith("turns:") }
        }
        val turnOk: Boolean
        if (relayServer == null) {
            turnOk = false
            items += DiagnosticItem(
                "TURN relay (za 4G/5G i udaljene mreže)",
                CheckStatus.WARN,
                "TURN server nije vraćen — rad na istom Wi-Fi-ju je moguć, ali 4G/5G može biti ograničen."
            )
        } else {
            turnOk = testIceCandidateType(
                context = context,
                iceServer = relayServer,
                relayOnly = true,
                expectedType = "relay"
            )
            items += DiagnosticItem(
                "TURN relay (za 4G/5G i udaljene mreže)",
                if (turnOk) CheckStatus.PASS else CheckStatus.FAIL,
                if (turnOk) "TURN server je prihvatio kredencijale i dodelio relay kanal."
                else "TURN server nije vratio relay kandidata."
            )
        }

        // 8. Uživo video/audio prenos i status telefona u bebinoj sobi (ako je soba trenutno povezana)
        if (liveWebRtcStats != null && (liveWebRtcStats.route == WebRtcConnectionRoute.DIRECT_P2P || liveWebRtcStats.route == WebRtcConnectionRoute.TURN_RELAY)) {
            val detail = buildString {
                append(if (hasLiveVideoTrack) "Video i audio prenos su aktivni" else "Audio veza aktivna (čeka video frejm)")
                liveWebRtcStats.rttMs?.let { append(" · Kašnjenje ${it}ms") }
                liveWebRtcStats.bitrateKbps?.let { append(" · Protok ${it} kbps") }
            }
            items += DiagnosticItem(
                "Prenos slike i zvuka uživo",
                if (hasLiveVideoTrack) CheckStatus.PASS else CheckStatus.WARN,
                detail
            )
        } else {
            items += DiagnosticItem(
                "Prenos slike i zvuka uživo",
                CheckStatus.WARN,
                "Trenutno nije otvorena aktivna veza sa sobom — stvarni video/audio prenos nije testiran u ovoj sesiji.",
                fixHint = "Povežite se na sobu kao Roditelj za proveru uživo prenosa."
            )
        }

        if (liveCameraTelemetry != null && liveCameraTelemetry.lastTelemetryAtMillis > 0L) {
            val bat = liveCameraTelemetry.batteryPercent
            val camStatus = when {
                !liveCameraTelemetry.cameraOnline -> CheckStatus.FAIL
                bat in 1..settings.lowBatteryThreshold && !liveCameraTelemetry.isCharging -> CheckStatus.FAIL
                liveCameraTelemetry.batteryOptimized || liveCameraTelemetry.isPowerSaveMode -> CheckStatus.WARN
                else -> CheckStatus.PASS
            }
            val camDetail = buildString {
                append("Kamera online · Baterija: ")
                append(if (bat >= 0) "$bat%" else "nepoznato")
                if (liveCameraTelemetry.isCharging) append(" (na punjaču)")
                if (liveCameraTelemetry.batteryOptimized) append(" · Upozorenje: aktivna optimizacija baterije na kameri")
                if (liveCameraTelemetry.isPowerSaveMode) append(" · Sistemski Battery Saver aktivan")
            }
            items += DiagnosticItem("Telefon u bebinoj sobi", camStatus, camDetail)
        } else {
            items += DiagnosticItem(
                "Telefon u bebinoj sobi",
                CheckStatus.WARN,
                "Nema telemetrije sa telefona u sobi jer soba trenutno nije povezana."
            )
        }

        DiagnosticReport(
            items = items,
            readyForWifi = netType != NetworkTransportType.OFFLINE && signalingOk,
            readyForCellular = netType != NetworkTransportType.OFFLINE && signalingOk && turnOk
        )
    }

    @SuppressLint("MissingPermission")
    private fun probeLocalMicrophone(): Boolean {
        return runCatching {
            val rate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2048)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return false
            }
            try {
                rec.startRecording()
                val buf = ShortArray(256)
                val read = rec.read(buf, 0, buf.size)
                read >= 0
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
        }.getOrDefault(false)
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
                result.complete(false to "Povezivanje nije uspelo: ${t.localizedMessage ?: "Proverite internet i server"}")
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
