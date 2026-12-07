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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.makibaby.sleep.data.local.PairedDevice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.signaling.SignalingClient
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
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.SurfaceViewRenderer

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

    var savedDevices by remember { mutableStateOf(store.getPairedDevices()) }
    var selectedIdx by remember { mutableIntStateOf(0) }
    val activeDevice: PairedDevice? = savedDevices.getOrNull(selectedIdx)

    var manualRoom by remember { mutableStateOf("") }
    var manualToken by remember { mutableStateOf("") }
    var pairError by remember { mutableStateOf<String?>(null) }
    var revokedBanner by remember { mutableStateOf<String?>(null) }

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

    LaunchedEffect(activeDevice?.roomCode) {
        val target = activeDevice ?: return@LaunchedEffect
        val baseUrl = settings.resolveBackendBaseUrl()
        val remoteCfg = BackendConfigClient.fetchConfig(baseUrl)
        val effectiveWs = remoteCfg?.signalingWsUrl?.takeIf { it.isNotBlank() }
            ?: settings.effectiveSignalingUrl()
        val iceServers = BackendConfigClient.fetchEphemeralIceServers(
            settings = settings,
            roomCode = target.roomCode,
            authToken = target.authToken,
            deviceId = localDeviceId
        )

        webRtcManager.startLocalMedia(enableVideo = false, enableAudio = false)
        signalingClient.connect(
            signalingUrl = effectiveWs,
            roomCode = target.roomCode,
            authToken = target.authToken,
            role = DeviceRole.PARENT_TV,
            peerId = store.getOrCreatePeerId(),
            deviceId = localDeviceId,
            deviceSecret = store.getOrCreateDeviceSecret(),
            isTv = true,
            deviceName = "Android TV (${Build.MODEL})"
        )

        signalingClient.events.collect { msg ->
            when (msg.optString("type")) {
                "joined" -> {
                    if (msg.optBoolean("cameraOnline", false)) {
                        signalingClient.send(JSONObject().put("type", "request-offer"))
                    }
                }
                "camera-online" -> {
                    signalingClient.send(JSONObject().put("type", "request-offer"))
                }
                "device-revoked" -> {
                    store.removePairedDevice(target.roomCode)
                    savedDevices = store.getPairedDevices()
                    revokedBanner = "Pristup ovom TV uređaju je uklonjen sa roditeljskog telefona."
                }
                "offer" -> {
                    webRtcManager.handleIncomingOffer(
                        msg.getString("fromPeerId"),
                        msg.getJSONObject("sdp"),
                        iceServers
                    )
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
                        text = revokedBanner
                            ?: "TV prikaz služi isključivo za praćenje bebe uživo bez menjanja kamere.",
                        color = DarkMutedText,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = manualRoom,
                        onValueChange = { manualRoom = it.uppercase() },
                        label = { Text("Kod sobe (npr. MAKI-XXXXXX)") },
                        singleLine = true,
                        colors = tvTextFieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = manualToken,
                        onValueChange = { manualToken = it },
                        label = { Text("Sigurnosni ključ") },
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
                                val code = manualRoom.trim()
                                val token = manualToken.trim()
                                if (code.length < 4 || token.length < 8) {
                                    pairError = "Unesite važeći kod sobe i ključ."
                                    return@Button
                                }
                                scope.launch {
                                    val res = BackendConfigClient.registerDevice(
                                        baseUrl = settings.resolveBackendBaseUrl(),
                                        roomCode = code,
                                        authToken = token,
                                        deviceId = localDeviceId,
                                        deviceSecret = store.getOrCreateDeviceSecret(),
                                        requestedRole = DeviceRole.PARENT_TV,
                                        deviceName = "Android TV (${Build.MODEL})",
                                        isTv = true
                                    )
                                    res.onSuccess {
                                        val dev = PairedDevice(
                                            roomCode = code,
                                            authToken = token,
                                            deviceName = "Kamera $code",
                                            role = "CAMERA",
                                            pairedAtMillis = System.currentTimeMillis()
                                        )
                                        store.savePairedDevice(dev)
                                        savedDevices = store.getPairedDevices()
                                        selectedIdx = 0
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
                        val isLive = stats.route == WebRtcConnectionRoute.DIRECT_P2P ||
                            stats.route == WebRtcConnectionRoute.TURN_RELAY
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .background(if (isLive) CalmEmeraldDark else SoftPastelBlue, CircleShape)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = activeDevice.deviceName,
                                style = MaterialTheme.typography.titleLarge,
                                color = LightBodyText,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = (if (isLive) "Uživo iz bebine sobe" else "Povezivanje sa kamerom...") +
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
                                onClick = { selectedIdx = (selectedIdx + 1) % savedDevices.size },
                                modifier = Modifier
                                    .onFocusChanged { switchFocused = it.isFocused }
                                    .focusable(),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(
                                    if (switchFocused) 3.dp else 1.dp,
                                    if (switchFocused) SoftPastelBlue else MidnightBorder
                                )
                            ) {
                                Text("Sledeća kamera", color = LightBodyText)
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
                    if (track != null) {
                        AndroidView(
                            factory = { ctx ->
                                SurfaceViewRenderer(ctx).apply {
                                    init(webRtcManager.eglBase.eglBaseContext, null)
                                    track.addSink(this)
                                }
                            },
                            update = { renderer -> track.addSink(renderer) },
                            onRelease = { renderer ->
                                track.removeSink(renderer)
                                renderer.release()
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = "Čekanje video signala iz bebine sobe...",
                                style = MaterialTheme.typography.titleLarge,
                                color = SoftPastelBlue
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
