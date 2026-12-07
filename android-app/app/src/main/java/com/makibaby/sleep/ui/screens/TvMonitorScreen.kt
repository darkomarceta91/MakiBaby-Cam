package com.makibaby.sleep.ui.screens

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.makibaby.sleep.data.local.PairedDevice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.data.remote.EphemeralIceBundle
import com.makibaby.sleep.signaling.SignalingClient
import com.makibaby.sleep.ui.components.WebRtcVideoSurface
import com.makibaby.sleep.ui.theme.CalmEmeraldDark
import com.makibaby.sleep.ui.theme.DarkMutedText
import com.makibaby.sleep.ui.theme.DeepMidnight
import com.makibaby.sleep.ui.theme.ElevatedMidnight
import com.makibaby.sleep.ui.theme.LightBodyText
import com.makibaby.sleep.ui.theme.MidnightBlue
import com.makibaby.sleep.ui.theme.MidnightBorder
import com.makibaby.sleep.ui.theme.PureWhite
import com.makibaby.sleep.ui.theme.SoftMidnight
import com.makibaby.sleep.ui.theme.SoftPastelBlue
import com.makibaby.sleep.ui.theme.SoftRoseAlertDark
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.webrtc.WebRtcConnectionRoute
import com.makibaby.sleep.webrtc.WebRtcManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.PeerConnection

@Composable
fun TvMonitorScreen(
    isNativeTvLocked: Boolean,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SecureDeviceStore(context) }
    val settings = remember { store.getSettings() }
    val localDeviceId = remember { store.getOrCreateDeviceId() }
    val localDeviceSecret = remember { store.getOrCreateDeviceSecret() }

    var savedDevices by remember { mutableStateOf(store.getPairedDevices()) }
    var selectedRoomKey by remember {
        mutableStateOf(savedDevices.firstOrNull()?.let { it.roomId.ifBlank { it.roomName } })
    }
    var roomSwitchEpoch by remember { mutableIntStateOf(0) }
    val activeDevice: PairedDevice? = savedDevices.firstOrNull { d ->
        val key = d.roomId.ifBlank { d.roomName }
        key == selectedRoomKey
    } ?: savedDevices.firstOrNull()

    var manualRoomName by remember { mutableStateOf("") }
    var pairError by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var accessApproved by remember { mutableStateOf(false) }
    var iceBundle by remember { mutableStateOf<EphemeralIceBundle?>(null) }

    var muted by remember { mutableStateOf(false) }
    var soundLevel by remember { mutableFloatStateOf(0f) }
    var cameraBattery by remember { mutableIntStateOf(-1) }

    val signalingClient = remember { SignalingClient(scope) }
    val webRtcManager = remember {
        WebRtcManager(context, scope, signalingClient, role = DeviceRole.PARENT_TV)
    }

    val remoteTrack by webRtcManager.remoteVideoTrack.collectAsState()
    val stats by webRtcManager.stats.collectAsState()

    LaunchedEffect(muted) {
        webRtcManager.setRemoteAudioVolume(if (muted) 0f else 1f)
    }

    suspend fun resolveFreshTvIceServers(roomId: String, roomName: String): List<PeerConnection.IceServer> {
        val existing = iceBundle
        if (existing != null && !existing.isExpired() && !existing.needsRefresh()) {
            return existing.iceServers
        }
        val next = BackendConfigClient.fetchEphemeralIceBundle(
            settings = settings,
            roomId = roomId,
            roomName = roomName,
            deviceId = localDeviceId,
            deviceSecret = localDeviceSecret
        )
        val chosen = if (next.fromBackend) next else if (existing != null && !existing.isExpired()) existing else next
        iceBundle = chosen
        return chosen.iceServers
    }

    LaunchedEffect(activeDevice != null, roomSwitchEpoch) {
        val target = activeDevice ?: return@LaunchedEffect
        val targetStableKey = target.roomId.ifBlank { target.roomName }
        if (selectedRoomKey != targetStableKey) {
            selectedRoomKey = targetStableKey
        }
        accessApproved = false
        statusBanner = null
        iceBundle = null
        signalingClient.disconnect()
        webRtcManager.resetPeersForReconnect()

        webRtcManager.iceServersProvider = {
            val cur = activeDevice ?: target
            resolveFreshTvIceServers(cur.roomId, cur.roomName)
        }

        val baseUrl = settings.resolveBackendBaseUrl()
        val remoteCfg = BackendConfigClient.fetchConfig(baseUrl)
        val effectiveWs = remoteCfg?.signalingWsUrl?.takeIf { it.isNotBlank() }
            ?: settings.effectiveSignalingUrl()

        webRtcManager.startLocalMedia(enableVideo = false, enableAudio = false)
        signalingClient.connect(
            signalingUrl = effectiveWs,
            roomId = target.roomId,
            roomName = target.roomName,
            role = DeviceRole.PARENT_TV,
            peerId = store.getOrCreatePeerId(),
            deviceId = localDeviceId,
            deviceSecret = localDeviceSecret,
            isTv = true,
            deviceName = "Android TV (${Build.MODEL})",
            deviceType = "ANDROID_TV"
        )

        val refreshJob = scope.launch {
            while (isActive) {
                delay(180_000L)
                if (accessApproved && iceBundle?.needsRefresh() == true) {
                    val refreshed = resolveFreshTvIceServers(target.roomId, target.roomName)
                    webRtcManager.updateActiveIceServers(refreshed)
                }
            }
        }

        try {
            signalingClient.events.collect { msg ->
                when (msg.optString("type")) {
                    "access-pending" -> {
                        accessApproved = false
                        statusBanner = msg.optString("message", "Čeka se odobrenje vlasnika sobe...")
                    }
                    "joined", "access-approved" -> {
                        accessApproved = true
                        statusBanner = null
                        val srvRoomId = msg.optString("roomId", target.roomId)
                        val srvRoomName = msg.optString("roomName", target.roomName)
                        if (srvRoomId.isNotBlank() && srvRoomName.isNotBlank() &&
                            (srvRoomId != target.roomId || srvRoomName != target.roomName)
                        ) {
                            store.savePairedDevice(
                                target.copy(roomId = srvRoomId, roomName = srvRoomName, deviceName = srvRoomName)
                            )
                            selectedRoomKey = srvRoomId
                            savedDevices = store.getPairedDevices()
                        }
                        resolveFreshTvIceServers(srvRoomId, srvRoomName)
                        if (msg.optBoolean("cameraOnline", false)) {
                            signalingClient.send(JSONObject().put("type", "request-offer"))
                        }
                    }
                    "room-renamed" -> {
                        val newName = msg.optString("roomName", "")
                        val rid = msg.optString("roomId", target.roomId)
                        if (newName.isNotBlank()) {
                            store.updatePairedRoomName(rid, newName)
                            if (rid.isNotBlank()) selectedRoomKey = rid
                            savedDevices = store.getPairedDevices()
                            signalingClient.updateJoinRoomName(rid, newName)
                        }
                    }
                    "camera-online" -> {
                        if (accessApproved) {
                            signalingClient.send(JSONObject().put("type", "request-offer"))
                        }
                    }
                    "device-revoked", "device-blocked", "access-rejected" -> {
                        accessApproved = false
                        store.removePairedDevice(target.roomId.ifBlank { target.roomName })
                        val nextList = store.getPairedDevices()
                        savedDevices = nextList
                        selectedRoomKey = nextList.firstOrNull()?.let { it.roomId.ifBlank { it.roomName } }
                        roomSwitchEpoch++
                        statusBanner = msg.optString("message", "Pristup ovom TV uređaju je uklonjen.")
                    }
                    "offer" -> {
                        if (accessApproved) {
                            val servers = resolveFreshTvIceServers(target.roomId, target.roomName)
                            webRtcManager.handleIncomingOffer(
                                msg.getString("fromPeerId"),
                                msg.getJSONObject("sdp"),
                                servers
                            )
                        }
                    }
                    "ice-candidate" -> {
                        webRtcManager.handleIncomingIce(
                            msg.getString("fromPeerId"),
                            msg.getJSONObject("candidate")
                        )
                    }
                    "telemetry" -> {
                        soundLevel = msg.optDouble("soundLevel", 0.0).toFloat()
                        cameraBattery = msg.optInt("batteryPercent", -1)
                    }
                }
            }
        } finally {
            refreshJob.cancel()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            signalingClient.disconnect()
            webRtcManager.release()
        }
    }

    val tvBackdrop = remember {
        Brush.verticalGradient(
            listOf(DeepMidnight, MidnightBlue, Color(0xFF0E1B3A))
        )
    }

    val tvTextFieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = LightBodyText,
        unfocusedTextColor = LightBodyText,
        focusedBorderColor = SoftPastelBlue,
        unfocusedBorderColor = MidnightBorder,
        focusedLabelColor = SoftPastelBlue,
        unfocusedLabelColor = DarkMutedText,
        cursorColor = SoftPastelBlue
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tvBackdrop)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp)
    ) {
        if (activeDevice == null) {
            Card(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(0.75f),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = SoftMidnight),
                border = BorderStroke(1.dp, MidnightBorder)
            ) {
                Column(
                    modifier = Modifier.padding(28.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Tv,
                            contentDescription = null,
                            tint = SoftPastelBlue,
                            modifier = Modifier.size(34.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "MakiBaby Sleep — TV Prikaz",
                            style = MaterialTheme.typography.headlineSmall,
                            color = LightBodyText,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = statusBanner
                            ?: "Unesite naziv sobe da biste zatražili gledanje uživo na TV ekranu (bez lozinke i bez upravljanja kamerom).",
                        color = DarkMutedText,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = manualRoomName,
                        onValueChange = { manualRoomName = it },
                        label = { Text("Naziv sobe (npr. SOBA-XXXXXX)") },
                        singleLine = true,
                        colors = tvTextFieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    pairError?.let {
                        Text(text = it, color = SoftRoseAlertDark)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        var connectFocused by remember { mutableStateOf(false) }
                        Button(
                            onClick = {
                                val roomName = manualRoomName.trim()
                                if (roomName.length < 3) {
                                    pairError = "Unesite važeći naziv sobe (najmanje 3 znaka)."
                                    return@Button
                                }
                                scope.launch {
                                    val res = BackendConfigClient.registerDevice(
                                        baseUrl = settings.resolveBackendBaseUrl(),
                                        roomId = "",
                                        roomName = roomName,
                                        deviceId = localDeviceId,
                                        deviceSecret = localDeviceSecret,
                                        requestedRole = DeviceRole.PARENT_TV,
                                        deviceName = "Android TV (${Build.MODEL})",
                                        isTv = true
                                    )
                                    res.onSuccess { reg ->
                                        val dev = PairedDevice(
                                            roomId = reg.roomId,
                                            roomName = reg.roomName.ifBlank { roomName },
                                            deviceName = reg.roomName.ifBlank { roomName },
                                            role = "CAMERA",
                                            pairedAtMillis = System.currentTimeMillis()
                                        )
                                        store.savePairedDevice(dev)
                                        savedDevices = store.getPairedDevices()
                                        selectedRoomKey = dev.roomId.ifBlank { dev.roomName }
                                        roomSwitchEpoch++
                                        pairError = null
                                    }.onFailure { err ->
                                        pairError = err.message
                                    }
                                }
                            },
                            modifier = Modifier
                                .onFocusChanged { connectFocused = it.isFocused }
                                .focusable(),
                            shape = RoundedCornerShape(14.dp),
                            border = if (connectFocused) BorderStroke(3.dp, SoftPastelBlue) else null,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SoftPastelBlue,
                                contentColor = DeepMidnight
                            )
                        ) {
                            Text("Poveži TV", fontWeight = FontWeight.Bold)
                        }

                        if (!isNativeTvLocked) {
                            var backFocused by remember { mutableStateOf(false) }
                            OutlinedButton(
                                onClick = onExit,
                                modifier = Modifier
                                    .onFocusChanged { backFocused = it.isFocused }
                                    .focusable(),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(
                                    if (backFocused) 3.dp else 1.dp,
                                    if (backFocused) SoftPastelBlue else MidnightBorder
                                )
                            ) {
                                Text("Nazad", color = LightBodyText)
                            }
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val isLive = accessApproved && (stats.route == WebRtcConnectionRoute.DIRECT_P2P ||
                            stats.route == WebRtcConnectionRoute.TURN_RELAY)
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .background(if (isLive) CalmEmeraldDark else SoftPastelBlue, CircleShape)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = activeDevice.roomName,
                                style = MaterialTheme.typography.titleLarge,
                                color = LightBodyText,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = (statusBanner ?: if (isLive) "Uživo iz bebine sobe" else "Povezivanje sa kamerom...") +
                                    (if (cameraBattery >= 0) " · Baterija $cameraBattery%" else ""),
                                style = MaterialTheme.typography.bodyMedium,
                                color = DarkMutedText
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (savedDevices.size > 1) {
                            var switchFocused by remember { mutableStateOf(false) }
                            OutlinedButton(
                                onClick = {
                                    val curIdx = savedDevices.indexOfFirst { d ->
                                        d.roomId.ifBlank { d.roomName } == (activeDevice.roomId.ifBlank { activeDevice.roomName })
                                    }.coerceAtLeast(0)
                                    val next = savedDevices[(curIdx + 1) % savedDevices.size]
                                    selectedRoomKey = next.roomId.ifBlank { next.roomName }
                                    roomSwitchEpoch++
                                },
                                modifier = Modifier
                                    .onFocusChanged { switchFocused = it.isFocused }
                                    .focusable(),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(
                                    if (switchFocused) 3.dp else 1.dp,
                                    if (switchFocused) SoftPastelBlue else MidnightBorder
                                )
                            ) {
                                Text("Sledeća soba", color = LightBodyText)
                            }
                        }

                        var muteFocused by remember { mutableStateOf(false) }
                        Button(
                            onClick = { muted = !muted },
                            modifier = Modifier
                                .onFocusChanged { muteFocused = it.isFocused }
                                .focusable(),
                            shape = RoundedCornerShape(14.dp),
                            border = if (muteFocused) BorderStroke(3.dp, PureWhite) else null,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (muted) SoftRoseAlertDark else ElevatedMidnight,
                                contentColor = if (muted) DeepMidnight else LightBodyText
                            )
                        ) {
                            Icon(
                                if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (muted) "Utišano" else "Zvuk")
                        }

                        if (!isNativeTvLocked) {
                            var exitFocused by remember { mutableStateOf(false) }
                            OutlinedButton(
                                onClick = onExit,
                                modifier = Modifier
                                    .onFocusChanged { exitFocused = it.isFocused }
                                    .focusable(),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(
                                    if (exitFocused) 3.dp else 1.dp,
                                    if (exitFocused) SoftPastelBlue else MidnightBorder
                                )
                            ) {
                                Text("Izlaz", color = LightBodyText)
                            }
                        }
                    }
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.Black),
                    border = BorderStroke(1.dp, MidnightBorder)
                ) {
                    val track = remoteTrack
                    if (accessApproved && track != null) {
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
                                text = statusBanner ?: "Čekanje video signala iz bebine sobe...",
                                style = MaterialTheme.typography.titleLarge,
                                color = SoftPastelBlue,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                LinearProgressIndicator(
                    progress = { soundLevel },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = SoftPastelBlue,
                    trackColor = SoftMidnight
                )
            }
        }
    }
}
