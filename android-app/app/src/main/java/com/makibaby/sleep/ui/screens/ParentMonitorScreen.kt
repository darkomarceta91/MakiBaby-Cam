package com.makibaby.sleep.ui.screens

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NightlightRound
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.makibaby.sleep.MakiBabyApp
import com.makibaby.sleep.R
import com.makibaby.sleep.cast.CastHelper
import com.makibaby.sleep.data.local.PairedDevice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.local.SleepDatabase
import com.makibaby.sleep.data.local.SleepSessionEntity
import com.makibaby.sleep.data.local.TrustedRoomDevice
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.data.remote.RemoteBackendConfig
import com.makibaby.sleep.signaling.SignalingClient
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.ui.theme.PureWhite
import com.makibaby.sleep.ui.theme.SoftPastelBlue
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.webrtc.VideoQualityPreset
import com.makibaby.sleep.webrtc.WebRtcConnectionRoute
import com.makibaby.sleep.webrtc.WebRtcManager
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.PeerConnection
import org.webrtc.SurfaceViewRenderer

@Composable
fun ParentMonitorScreen(
    device: PairedDevice,
    onFullscreenChange: (Boolean) -> Unit = {},
    onDisconnect: () -> Unit,
    onDeviceRevoked: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SecureDeviceStore(context) }
    val settings = remember { store.getSettings() }
    val db = remember { SleepDatabase.getInstance(context) }
    val localDeviceId = remember { store.getOrCreateDeviceId() }
    val colors = MakiTheme.colors

    val signalingClient = remember { SignalingClient(scope) }
    val webRtcManager = remember {
        WebRtcManager(context, scope, signalingClient, role = DeviceRole.PARENT_MOBILE)
    }

    var cameraBattery by remember { mutableIntStateOf(-1) }
    var soundLevel by remember { mutableFloatStateOf(0f) }
    var isTalking by remember { mutableStateOf(false) }
    var nightMode by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var speakerMuted by remember { mutableStateOf(false) }
    var speakerVolume by remember { mutableFloatStateOf(0.85f) }
    var selectedQuality by remember { mutableStateOf(VideoQualityPreset.AUTO) }
    var remoteConfig by remember { mutableStateOf<RemoteBackendConfig?>(null) }
    var castStatus by remember { mutableStateOf<String?>(null) }
    var trustedDevices by remember { mutableStateOf<List<TrustedRoomDevice>>(emptyList()) }

    var sessionId by remember { mutableStateOf<Long?>(null) }
    val sessionStartMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var soundAlerts by remember { mutableIntStateOf(0) }
    var motionAlerts by remember { mutableIntStateOf(0) }

    val remoteTrack by webRtcManager.remoteVideoTrack.collectAsState()
    val stats by webRtcManager.stats.collectAsState()

    LaunchedEffect(isFullscreen) {
        onFullscreenChange(isFullscreen)
    }

    LaunchedEffect(speakerVolume, speakerMuted) {
        webRtcManager.setRemoteAudioVolume(if (speakerMuted) 0f else speakerVolume)
    }

    LaunchedEffect(device.roomCode) {
        val audioMgr = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioMgr.mode = AudioManager.MODE_IN_COMMUNICATION
        audioMgr.isSpeakerphoneOn = true

        val insertedId = db.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = sessionStartMs,
                endTimeMillis = null,
                role = "PARENT",
                pairedDeviceName = device.deviceName
            )
        )
        sessionId = insertedId

        val baseUrl = settings.resolveBackendBaseUrl()
        val fetchedCfg = BackendConfigClient.fetchConfig(baseUrl)
        remoteConfig = fetchedCfg
        val effectiveWs = fetchedCfg?.signalingWsUrl?.takeIf { it.isNotBlank() }
            ?: settings.effectiveSignalingUrl()
        val iceServers: List<PeerConnection.IceServer> = BackendConfigClient.fetchEphemeralIceServers(
            settings = settings,
            roomCode = device.roomCode,
            authToken = device.authToken,
            deviceId = localDeviceId
        )

        webRtcManager.startLocalMedia(enableVideo = false, enableAudio = true)
        signalingClient.connect(
            signalingUrl = effectiveWs,
            roomCode = device.roomCode,
            authToken = device.authToken,
            role = DeviceRole.PARENT_MOBILE,
            peerId = store.getOrCreatePeerId(),
            deviceId = localDeviceId,
            deviceSecret = store.getOrCreateDeviceSecret(),
            isTv = false,
            deviceName = Build.MODEL
        )

        signalingClient.events.collect { msg ->
            when (msg.optString("type")) {
                "joined" -> {
                    parseTrustedList(msg)?.let { trustedDevices = it }
                    if (msg.optBoolean("cameraOnline", false)) {
                        signalingClient.send(JSONObject().put("type", "request-offer"))
                    }
                }
                "trusted-devices" -> {
                    parseTrustedList(msg)?.let { trustedDevices = it }
                }
                "device-revoked" -> {
                    store.removePairedDevice(device.roomCode)
                    onDeviceRevoked()
                }
                "camera-online" -> {
                    signalingClient.send(JSONObject().put("type", "request-offer"))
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
                    cameraBattery = msg.optInt("batteryPercent", -1)
                    soundLevel = msg.optDouble("soundLevel", 0.0).toFloat()
                    nightMode = msg.optBoolean("nightMode", nightMode)
                }
                "alert" -> {
                    val kind = msg.optString("alertKind", "SOUND")
                    if (kind == "MOTION") motionAlerts++ else soundAlerts++
                    showLocalAlertNotification(context, kind)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            onFullscreenChange(false)
            val sid = sessionId
            if (sid != null) {
                scope.launch {
                    db.sleepSessionDao().update(
                        SleepSessionEntity(
                            id = sid,
                            startTimeMillis = sessionStartMs,
                            endTimeMillis = System.currentTimeMillis(),
                            role = "PARENT",
                            pairedDeviceName = device.deviceName,
                            soundAlertsCount = soundAlerts,
                            motionAlertsCount = motionAlerts
                        )
                    )
                }
            }
            val audioMgr = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioMgr.mode = AudioManager.MODE_NORMAL
            signalingClient.disconnect()
            webRtcManager.release()
        }
    }

    val routeLabel = when (stats.route) {
        WebRtcConnectionRoute.DIRECT_P2P,
        WebRtcConnectionRoute.TURN_RELAY -> "Veza sa bebom je aktivna"
        WebRtcConnectionRoute.RECONNECTING -> "Ponovno povezivanje..."
        else -> "Povezivanje sa bebom..."
    }

    val statusDotColor = when (stats.route) {
        WebRtcConnectionRoute.DIRECT_P2P,
        WebRtcConnectionRoute.TURN_RELAY -> colors.statusSuccess
        WebRtcConnectionRoute.RECONNECTING -> colors.statusWarn
        else -> colors.accent
    }

    val castEnabled = CastHelper.isCastAvailable(remoteConfig?.castAppId ?: "")
    val otherTrusted = trustedDevices.filter {
        it.deviceId != localDeviceId && !it.revoked && it.role != "CAMERA"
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
                    if (isFullscreen) {
                        Modifier
                    } else {
                        Modifier
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    }
                ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!isFullscreen) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .background(statusDotColor, CircleShape)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = routeLabel,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                            Text(
                                text = if (cameraBattery >= 0) {
                                    "${device.deviceName} · Baterija kamere $cameraBattery%"
                                } else {
                                    "${device.deviceName} · Šifrovana privatna veza"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary
                            )
                        }
                    }

                    if (castEnabled) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AndroidView(factory = { ctx -> CastHelper.buildMediaRouteButton(ctx) })
                            IconButton(onClick = {
                                scope.launch {
                                    val res = BackendConfigClient.createCastSession(
                                        baseUrl = settings.resolveBackendBaseUrl(),
                                        roomCode = device.roomCode,
                                        authToken = device.authToken,
                                        actorDeviceId = localDeviceId
                                    )
                                    res.onSuccess { info ->
                                        CastHelper.sendStartCastCommand(
                                            context = context,
                                            sessionInfo = info,
                                            cameraName = device.deviceName,
                                            onStatus = { msg -> castStatus = msg }
                                        )
                                    }.onFailure { err ->
                                        castStatus = err.message
                                    }
                                }
                            }) {
                                Icon(
                                    Icons.Rounded.Cast,
                                    contentDescription = "Prikaži na TV-u",
                                    tint = colors.textPrimary
                                )
                            }
                        }
                    }
                }

                castStatus?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accent
                    )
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
                                text = "Čekanje slike sa kamere...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SoftPastelBlue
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
                            imageVector = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                            contentDescription = "Ceo ekran",
                            tint = Color.White
                        )
                    }
                }
            }

            if (!isFullscreen) {
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                    border = BorderStroke(1.dp, colors.cardBorder)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                speakerMuted = !speakerMuted
                                val audioMgr = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                                audioMgr.isSpeakerphoneOn = !speakerMuted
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
                                    speakerMuted = false
                                    speakerVolume = it
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.accent,
                                    activeTrackColor = colors.accent,
                                    inactiveTrackColor = colors.accentSoft
                                ),
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .background(
                                    if (isTalking) colors.buttonPrimaryBg else colors.accentSoft,
                                    RoundedCornerShape(16.dp)
                                )
                                .pointerInput(Unit) {
                                    detectTapGestures(
                                        onPress = {
                                            isTalking = true
                                            webRtcManager.setLocalAudioEnabled(true)
                                            tryAwaitRelease()
                                            isTalking = false
                                            webRtcManager.setLocalAudioEnabled(false)
                                        }
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.Mic,
                                    contentDescription = null,
                                    tint = if (isTalking) colors.buttonPrimaryFg else colors.accent
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (isTalking) "Govorite bebi..." else "Držite za govor sa bebom",
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isTalking) colors.buttonPrimaryFg else colors.textPrimary
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            nightMode = !nightMode
                            signalingClient.send(JSONObject().apply {
                                put("type", "control")
                                put("command", "NIGHT_MODE")
                                put("enabled", nightMode)
                            })
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, if (nightMode) colors.accent else colors.cardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (nightMode) colors.accentSoft else colors.cardSurface,
                            contentColor = colors.textPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                    ) {
                        Icon(Icons.Rounded.NightlightRound, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Noćni režim", maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = {
                            val next = when (selectedQuality) {
                                VideoQualityPreset.AUTO -> VideoQualityPreset.HIGH
                                VideoQualityPreset.HIGH -> VideoQualityPreset.MEDIUM
                                VideoQualityPreset.MEDIUM -> VideoQualityPreset.LOW
                                VideoQualityPreset.LOW -> VideoQualityPreset.AUTO
                            }
                            selectedQuality = next
                            signalingClient.send(JSONObject().apply {
                                put("type", "control")
                                put("command", "QUALITY")
                                put("value", next.name)
                            })
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.cardSurface,
                            contentColor = colors.textPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                    ) {
                        val label = when (selectedQuality) {
                            VideoQualityPreset.HIGH -> "Visok"
                            VideoQualityPreset.MEDIUM -> "Srednji"
                            VideoQualityPreset.LOW -> "Nizak"
                            VideoQualityPreset.AUTO -> "Auto"
                        }
                        Text("Slika: $label", maxLines = 1)
                    }
                }

                if (otherTrusted.isNotEmpty()) {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                        border = BorderStroke(1.dp, colors.cardBorder)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "Ostali povezani uređaji (${otherTrusted.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary
                            )
                            otherTrusted.take(2).forEach { td ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = td.deviceName,
                                        modifier = Modifier.weight(1f),
                                        color = colors.textPrimary,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    IconButton(onClick = {
                                        signalingClient.send(
                                            JSONObject()
                                                .put("type", "revoke-device")
                                                .put("targetDeviceId", td.deviceId)
                                        )
                                    }) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "Ukloni",
                                            tint = colors.statusError
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = onDisconnect,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.statusError,
                        contentColor = PureWhite
                    )
                ) {
                    Text("Prekini vezu", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private fun parseTrustedList(msg: JSONObject): List<TrustedRoomDevice>? {
    val arr = msg.optJSONArray("devices") ?: msg.optJSONArray("trustedDevices") ?: return null
    val out = mutableListOf<TrustedRoomDevice>()
    for (i in 0 until arr.length()) {
        val obj = arr.getJSONObject(i)
        out.add(
            TrustedRoomDevice(
                deviceId = obj.getString("deviceId"),
                deviceName = obj.optString("deviceName", "Uređaj"),
                role = obj.optString("role", "PARENT_MOBILE"),
                online = obj.optBoolean("online", false),
                revoked = obj.optBoolean("revoked", false)
            )
        )
    }
    return out
}

private fun showLocalAlertNotification(context: Context, kind: String) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        return
    }
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val (title, body) = when (kind) {
        "CRY_DETECTED" -> "Zvuk u bebinoj sobi" to "Čuje se plač u bebinoj sobi."
        "MOTION" -> "Pokret u bebinoj sobi" to "Beba se pomerila u krevecu."
        else -> "Zvuk u bebinoj sobi" to "Zabeležen je jači zvuk u sobi."
    }
    val notif = NotificationCompat.Builder(context, MakiBabyApp.CHANNEL_ALERTS)
        .setSmallIcon(R.drawable.ic_launcher_foreground)
        .setContentTitle(title)
        .setContentText(body)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setAutoCancel(true)
        .build()
    manager.notify((System.currentTimeMillis() % 10000).toInt(), notif)
}
