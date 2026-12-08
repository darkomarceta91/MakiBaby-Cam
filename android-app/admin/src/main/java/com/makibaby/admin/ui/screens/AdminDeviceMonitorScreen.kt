package com.makibaby.admin.ui.screens

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.makibaby.admin.data.AdminStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.data.remote.CentralDeviceSummary
import com.makibaby.sleep.signaling.SignalingClient
import com.makibaby.sleep.signaling.SignalingStatus
import com.makibaby.sleep.ui.components.WebRtcVideoSurface
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.ui.theme.PureWhite
import com.makibaby.sleep.ui.theme.SoftPastelBlue
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.webrtc.WebRtcConnectionRoute
import com.makibaby.sleep.webrtc.WebRtcManager
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
fun AdminDeviceMonitorScreen(
    deviceId: String,
    onBack: () -> Unit,
    onSessionRevoked: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { AdminStore(context) }
    val colors = MakiTheme.colors

    val settings = remember { store.getMonitorSettings() }
    val baseUrl = remember { store.resolveBaseUrl() }
    val token = remember { store.getToken() }
    val monitorPeerId = remember { "${store.getOrCreatePeerId()}-watch" }

    val signalingClient = remember { SignalingClient(scope, pingIntervalSeconds = 20L) }
    val webRtcManager = remember {
        WebRtcManager(context, scope, signalingClient, role = DeviceRole.ADMIN).apply {
            adminTargetDeviceId = deviceId
            iceServersProvider = {
                BackendConfigClient.fetchAdminIceBundle(settings, token, deviceId).iceServers
            }
        }
    }

    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    var audioFocusRequest by remember { mutableStateOf<AudioFocusRequest?>(null) }

    var deviceSummary by remember { mutableStateOf<CentralDeviceSummary?>(null) }
    var commandError by remember { mutableStateOf<String?>(null) }
    var isFullscreen by remember { mutableStateOf(false) }
    var speakerMuted by remember { mutableStateOf(false) }
    var speakerVolume by remember { mutableFloatStateOf(0.85f) }

    val signalingStatus by signalingClient.status.collectAsState()
    val remoteVideoTrack by webRtcManager.remoteVideoTrack.collectAsState()
    val stats by webRtcManager.stats.collectAsState()

    fun applyVolume() {
        val vol = if (speakerMuted) 0f else speakerVolume
        webRtcManager.setRemoteAudioVolume(vol)
    }

    fun configureAudioForMonitoring() {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)
            .build()
        audioFocusRequest = req
        audioManager.requestAudioFocus(req)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val speaker = audioManager.availableCommunicationDevices.firstOrNull {
                it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }
            if (speaker != null) {
                runCatching { audioManager.setCommunicationDevice(speaker) }
            }
        } else {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = true
        }
    }

    fun sendMonitorCommand(cmd: String) {
        commandError = null
        val ok = signalingClient.send(JSONObject().apply {
            put("type", "admin-command")
            put("targetDeviceId", deviceId)
            put("command", cmd)
        })
        if (!ok) {
            scope.launch {
                BackendConfigClient.adminSendDeviceCommand(baseUrl, token, deviceId, cmd, monitorPeerId)
                    .onSuccess { updated -> deviceSummary = updated }
                    .onFailure { err -> commandError = err.message ?: "Komanda nije uspela." }
            }
        }
        if (cmd == "stop-monitoring") {
            webRtcManager.resetPeersForReconnect()
        }
    }

    LaunchedEffect(deviceId) {
        if (token.isBlank()) {
            onSessionRevoked()
            return@LaunchedEffect
        }
        configureAudioForMonitoring()
        BackendConfigClient.adminGetDevice(baseUrl, token, deviceId)
            .onSuccess { deviceSummary = it }
            .onFailure { commandError = it.message }

        val remoteCfg = BackendConfigClient.fetchConfig(baseUrl)
        val wsUrl = remoteCfg?.signalingWsUrl?.takeIf { it.isNotBlank() } ?: store.resolveWsUrl()
        signalingClient.connectAdmin(wsUrl, token, monitorPeerId)
    }

    LaunchedEffect(signalingClient) {
        signalingClient.events.collect { msg ->
            when (msg.optString("type")) {
                "admin-joined" -> {
                    // Otvaranje ekrana samo otvara watch sesiju, BEZ automatskog pokretanja mikrofona/kamere!
                    signalingClient.send(JSONObject().apply {
                        put("type", "admin-watch-open")
                        put("targetDeviceId", deviceId)
                    })
                }
                "admin-device-status" -> {
                    msg.optJSONObject("device")?.let {
                        val updated = BackendConfigClient.parseCentralDeviceJson(it)
                        if (updated.deviceId == deviceId) deviceSummary = updated
                    }
                }
                "admin-device-updated", "central-devices-updated" -> {
                    val eventDevId = msg.optString("deviceId")
                    val devObj = msg.optJSONObject("device")
                    if (devObj != null) {
                        val updated = BackendConfigClient.parseCentralDeviceJson(devObj)
                        if (updated.deviceId == deviceId) {
                            deviceSummary = updated
                            if (!updated.micActive && !updated.cameraActive) {
                                webRtcManager.resetPeersForReconnect()
                            }
                            if (updated.consentStatus.wireValue != "granted") {
                                commandError = "Korisnik je opozvao saglasnost za ovaj uređaj."
                                webRtcManager.resetPeersForReconnect()
                            }
                        }
                    } else if (eventDevId == deviceId && msg.has("device") && msg.isNull("device")) {
                        deviceSummary = deviceSummary?.copy(online = false, micActive = false, cameraActive = false)
                        commandError = "Ovlašćenje za ovaj uređaj je opozvano."
                        webRtcManager.resetPeersForReconnect()
                    }
                }
                "admin-command-ack" -> {
                    if (msg.optString("deviceId") == deviceId) {
                        msg.optJSONObject("device")?.let {
                            deviceSummary = BackendConfigClient.parseCentralDeviceJson(it)
                        }
                    }
                }
                "central-command-error" -> {
                    if (msg.optString("deviceId").let { it.isBlank() || it == deviceId }) {
                        commandError = msg.optString("message", "Uređaj ne može da pokrene nadzor.")
                    }
                }
                "admin-access-revoked" -> {
                    commandError = msg.optString("message", "Saglasnost uređaja je opozvana.")
                    webRtcManager.resetPeersForReconnect()
                }
                "admin-session-revoked" -> {
                    store.clearSession()
                    onSessionRevoked()
                }
                "offer" -> {
                    val fromDev = msg.optString("fromDeviceId")
                    if (fromDev.isBlank() || fromDev == deviceId) {
                        val iceServers = BackendConfigClient.fetchAdminIceBundle(settings, token, deviceId).iceServers
                        webRtcManager.handleIncomingOffer(
                            msg.getString("fromPeerId"),
                            msg.getJSONObject("sdp"),
                            iceServers
                        )
                        applyVolume()
                    }
                }
                "ice-candidate" -> {
                    val fromDev = msg.optString("fromDeviceId")
                    if (fromDev.isBlank() || fromDev == deviceId) {
                        webRtcManager.handleIncomingIce(
                            msg.getString("fromPeerId"),
                            msg.getJSONObject("candidate")
                        )
                    }
                }
            }
        }
    }

    DisposableEffect(deviceId) {
        onDispose {
            signalingClient.send(JSONObject().apply {
                put("type", "admin-watch-close")
                put("targetDeviceId", deviceId)
            })
            audioFocusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { audioManager.clearCommunicationDevice() }
            }
            audioManager.mode = AudioManager.MODE_NORMAL
            signalingClient.disconnect()
            webRtcManager.release()
        }
    }

    val dev = deviceSummary
    val isOnline = dev?.online == true
    val micActive = dev?.micActive == true
    val cameraActive = dev?.cameraActive == true

    val headerStateText = when {
        dev == null -> "Učitavanje statusa..."
        !dev.online -> "Uređaj je Offline"
        dev.micActive && dev.cameraActive -> "Aktivan nadzor · Kamera + Zvuk"
        dev.cameraActive -> "Aktivan nadzor · Kamera"
        dev.micActive -> "Aktivan nadzor · Zvuk uživo"
        else -> "Pripravnost · Kamera i mikrofon su ugašeni"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (isFullscreen) Modifier.background(Color.Black)
                else Modifier.background(colors.screenBackgroundBrush)
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (isFullscreen) Modifier
                    else Modifier
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!isFullscreen) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Nazad", tint = colors.textPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = dev?.deviceName ?: "Daljinski nadzor",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(
                                        when {
                                            !isOnline -> colors.statusError
                                            micActive || cameraActive -> colors.statusWarn
                                            else -> colors.statusSuccess
                                        },
                                        CircleShape
                                    )
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = headerStateText,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary
                            )
                        }
                    }
                }

                commandError?.let { err ->
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                        border = BorderStroke(1.dp, colors.statusError)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(err, style = MaterialTheme.typography.labelMedium, color = colors.statusError, modifier = Modifier.weight(1f))
                            TextButton(onClick = { commandError = null }) {
                                Text("U redu", color = colors.accent)
                            }
                        }
                    }
                }
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = RoundedCornerShape(if (isFullscreen) 0.dp else 24.dp),
                colors = CardDefaults.cardColors(containerColor = Color.Black),
                border = if (isFullscreen) null else BorderStroke(1.dp, colors.cardBorder)
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    val track = remoteVideoTrack
                    if (cameraActive && track != null) {
                        WebRtcVideoSurface(
                            eglContext = webRtcManager.eglBase.eglBaseContext,
                            videoTrack = track,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = when {
                                    !isOnline -> "Uređaj je trenutno offline.\nKada se poveže na internet i uđe u pripravnost, kontrole će biti dostupne."
                                    micActive && !cameraActive ->
                                        "Slušanje zvuka uživo je aktivno.\nKamera je isključena dok ne pritisnete „Aktiviraj kameru”."
                                    cameraActive && track == null -> "Povezivanje video toka sa uređaja..."
                                    else -> "Uređaj je u režimu pripravnosti (PRIPRAVNOST).\nMikrofon i kamera su potpuno isključeni.\nIzaberite „Slušaj uživo” ili „Aktiviraj kameru”."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = SoftPastelBlue,
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    IconButton(
                        onClick = { isFullscreen = !isFullscreen },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .then(if (isFullscreen) Modifier.statusBarsPadding() else Modifier)
                            .padding(10.dp)
                            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                    ) {
                        Icon(
                            if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                            contentDescription = "Ceo ekran",
                            tint = Color.White
                        )
                    }
                }
            }

            if (!isFullscreen) {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                    border = BorderStroke(1.dp, colors.cardBorder)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                speakerMuted = !speakerMuted
                                applyVolume()
                            }) {
                                Icon(
                                    if (speakerMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                    contentDescription = "Zvuk",
                                    tint = if (speakerMuted) colors.statusError else colors.textPrimary
                                )
                            }
                            Slider(
                                value = speakerVolume,
                                onValueChange = {
                                    speakerVolume = it
                                    speakerMuted = false
                                    applyVolume()
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.accent,
                                    activeTrackColor = colors.accent,
                                    inactiveTrackColor = colors.accentSoft
                                ),
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = when (stats.route) {
                                    WebRtcConnectionRoute.DIRECT_P2P -> "P2P"
                                    WebRtcConnectionRoute.TURN_RELAY -> "TURN"
                                    WebRtcConnectionRoute.RECONNECTING -> "Spajanje"
                                    WebRtcConnectionRoute.CONNECTING -> "Veza..."
                                    WebRtcConnectionRoute.DISCONNECTED -> if (signalingStatus == SignalingStatus.CONNECTED) "Spreman" else "Offline"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                enabled = isOnline,
                                onClick = {
                                    sendMonitorCommand(if (micActive) "stop-mic" else "start-mic")
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (micActive) colors.statusSuccess else colors.buttonPrimaryBg,
                                    contentColor = if (micActive) PureWhite else colors.buttonPrimaryFg
                                )
                            ) {
                                Icon(
                                    if (micActive) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (micActive) "Zaustavi zvuk" else "Slušaj uživo", maxLines = 1)
                            }

                            Button(
                                enabled = isOnline,
                                onClick = {
                                    sendMonitorCommand(if (cameraActive) "stop-camera" else "start-camera")
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (cameraActive) colors.statusSuccess else colors.accentSoft,
                                    contentColor = if (cameraActive) PureWhite else colors.textPrimary
                                )
                            ) {
                                Icon(
                                    if (cameraActive) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (cameraActive) "Ugasi kameru" else "Aktiviraj kameru", maxLines = 1)
                            }
                        }

                        OutlinedButton(
                            enabled = isOnline && (micActive || cameraActive),
                            onClick = { sendMonitorCommand("stop-monitoring") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(
                                1.dp,
                                if (micActive || cameraActive) colors.statusError else colors.cardBorder
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = colors.statusError
                            )
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Završi nadzor (vrati u pripravnost)", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
