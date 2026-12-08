package com.makibaby.sleep.ui.screens

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.makibaby.sleep.audio.LullabyPlayer
import com.makibaby.sleep.cast.CastHelper
import com.makibaby.sleep.data.local.PairedDevice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.notification.NotificationHelper
import com.makibaby.sleep.service.ParentCameraTelemetry
import com.makibaby.sleep.service.ParentMonitorForegroundService
import com.makibaby.sleep.signaling.SignalingStatus
import com.makibaby.sleep.ui.components.PermissionRequiredDialog
import com.makibaby.sleep.ui.components.WebRtcVideoSurface
import com.makibaby.sleep.ui.components.isAnyPermissionPermanentlyDenied
import com.makibaby.sleep.ui.components.openAppSettings
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.ui.theme.PureWhite
import com.makibaby.sleep.ui.theme.SoftPastelBlue
import com.makibaby.sleep.util.EnvironmentSensors
import com.makibaby.sleep.util.NetworkTransportType
import com.makibaby.sleep.webrtc.VideoQualityPreset
import com.makibaby.sleep.webrtc.WebRtcConnectionRoute
import com.makibaby.sleep.webrtc.WebRtcStatsSnapshot
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ParentMonitorScreen(
    device: PairedDevice,
    onFullscreenChange: (Boolean) -> Unit = {},
    onRoomRenamed: (String) -> Unit = {},
    onSwitchRoom: (PairedDevice) -> Unit = {},
    onOpenPreSleepCheck: () -> Unit = {},
    onDisconnect: () -> Unit,
    onDeviceRevoked: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SecureDeviceStore(context) }
    val settings = remember { store.getSettings() }
    val localDeviceId = remember { store.getOrCreateDeviceId() }
    val localDeviceSecret = remember { store.getOrCreateDeviceSecret() }
    val colors = MakiTheme.colors

    var service by remember { mutableStateOf<ParentMonitorForegroundService?>(null) }
    var serviceStartedAndSeenActive by remember { mutableStateOf(false) }

    var isTalking by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var showStatusPanel by remember { mutableStateOf(false) }
    var showLullabyDialog by remember { mutableStateOf(false) }
    var showRoomSwitcher by remember { mutableStateOf(false) }
    var castStatus by remember { mutableStateOf<String?>(null) }
    var showMicPermDialog by remember { mutableStateOf(false) }
    var micPermPermanentlyDenied by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    val savedRooms = remember(device) { store.getPairedDevices() }

    LaunchedEffect(device.roomId, device.roomName) {
        ParentMonitorForegroundService.startOrSwitchRoom(context, device)
    }

    DisposableEffect(Unit) {
        val intent = Intent(context, ParentMonitorForegroundService::class.java)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = (binder as? ParentMonitorForegroundService.LocalBinder)?.getService()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
            }
        }
        context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        onDispose {
            service?.setTalkToBaby(false)
            onFullscreenChange(false)
            runCatching { context.unbindService(connection) }
        }
    }

    val boundService = service

    DisposableEffect(lifecycleOwner, boundService) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                isTalking = false
                boundService?.setTalkToBaby(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val talkbackMicLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            micPermPermanentlyDenied = isAnyPermissionPermanentlyDenied(context, arrayOf(Manifest.permission.RECORD_AUDIO))
            showMicPermDialog = true
        }
    }

    val isMonitoring by (boundService?.isMonitoring?.collectAsState() ?: remember { mutableStateOf(true) })
    val currentRoomId by (boundService?.roomId?.collectAsState() ?: remember { mutableStateOf(device.roomId) })
    val currentRoomName by (boundService?.roomName?.collectAsState() ?: remember { mutableStateOf(device.roomName) })
    val accessState by (boundService?.accessState?.collectAsState() ?: remember { mutableStateOf("connecting") })
    val accessMessage by (boundService?.accessMessage?.collectAsState() ?: remember { mutableStateOf<String?>(null) })
    val remoteConfig by (boundService?.remoteConfig?.collectAsState() ?: remember { mutableStateOf(null) })
    val telemetry by (boundService?.telemetry?.collectAsState() ?: remember { mutableStateOf(ParentCameraTelemetry()) })
    val lastConnectedAtMillis by (boundService?.lastConnectedAtMillis?.collectAsState() ?: remember { mutableStateOf(null) })
    val audioRouteLabel by (boundService?.audioRouteLabel?.collectAsState() ?: remember { mutableStateOf("Zvučnik") })
    val audioFocusInterrupted by (boundService?.audioFocusInterrupted?.collectAsState() ?: remember { mutableStateOf(false) })
    val speakerMuted by (boundService?.speakerMuted?.collectAsState() ?: remember { mutableStateOf(false) })
    val speakerVolume by (boundService?.speakerVolume?.collectAsState() ?: remember { mutableStateOf(0.85f) })
    val selectedQuality by (boundService?.selectedQuality?.collectAsState() ?: remember { mutableStateOf(VideoQualityPreset.AUTO) })
    val standbyOnline by (boundService?.standbyOnline?.collectAsState() ?: remember { mutableStateOf(false) })
    val standbyState by (boundService?.standbyState?.collectAsState() ?: remember { mutableStateOf("OFFLINE") })
    val remoteMicActive by (boundService?.remoteMicActive?.collectAsState() ?: remember { mutableStateOf(false) })
    val remoteCameraActive by (boundService?.remoteCameraActive?.collectAsState() ?: remember { mutableStateOf(false) })
    val remoteCommandError by (boundService?.remoteCommandError?.collectAsState() ?: remember { mutableStateOf<String?>(null) })
    val signalingStatus by (boundService?.signalingClient?.status?.collectAsState()
        ?: remember { mutableStateOf(SignalingStatus.CONNECTING) })
    val remoteTrack by (boundService?.webRtcManager?.remoteVideoTrack?.collectAsState()
        ?: remember { mutableStateOf(null) })
    val stats by (boundService?.webRtcManager?.stats?.collectAsState()
        ?: remember { mutableStateOf(WebRtcStatsSnapshot()) })
    val unacknowledgedAlerts by NotificationHelper.unacknowledgedAlerts.collectAsState()

    LaunchedEffect(isMonitoring) {
        if (isMonitoring) {
            serviceStartedAndSeenActive = true
        } else if (serviceStartedAndSeenActive && boundService != null) {
            // Zaustavljeno iz notifikacije
            onDisconnect()
        }
    }

    LaunchedEffect(currentRoomName) {
        if (currentRoomName.isNotBlank() && currentRoomName != device.roomName) {
            onRoomRenamed(currentRoomName)
        }
    }

    LaunchedEffect(accessState) {
        if (accessState == "revoked") {
            boundService?.stopMonitoringCleanly()
            onDeviceRevoked()
        }
    }

    LaunchedEffect(isFullscreen) {
        onFullscreenChange(isFullscreen)
    }

    val isStandbyStreaming = !telemetry.cameraOnline && standbyOnline && (remoteMicActive || remoteCameraActive)
    val routeLabel = when (accessState) {
        "pending" -> "Čeka se odobrenje vlasnika"
        "blocked" -> "Uređaj je blokiran"
        "rejected" -> "Pristup odbijen"
        "revoked" -> "Pristup uklonjen"
        "error" -> "Soba nije dostupna"
        else -> when {
            signalingStatus == SignalingStatus.SERVER_UNAVAILABLE -> "Server se pokreće..."
            signalingStatus == SignalingStatus.CONNECTION_LOST -> "Veza prekinuta"
            !telemetry.cameraOnline && !standbyOnline && accessState == "approved" -> "Uređaj nije na mreži (Offline)"
            !telemetry.cameraOnline && standbyOnline && !remoteMicActive && !remoteCameraActive && accessState == "approved" ->
                "Pripravnost · kamera i mikrofon ugašeni"
            signalingStatus == SignalingStatus.RECONNECTING || stats.route == WebRtcConnectionRoute.RECONNECTING -> "Ponovno povezivanje..."
            stats.route == WebRtcConnectionRoute.DIRECT_P2P || stats.route == WebRtcConnectionRoute.TURN_RELAY ->
                if (isStandbyStreaming) "Aktivan daljinski nadzor" else "Povezano · Pozadinski zvuk aktivan"
            isStandbyStreaming -> "Pokretanje daljinskog nadzora..."
            else -> "Povezivanje..."
        }
    }

    val statusDotColor = when {
        accessState in listOf("blocked", "rejected", "revoked", "error") ||
            signalingStatus == SignalingStatus.CONNECTION_LOST -> colors.statusError
        accessState == "pending" ||
            signalingStatus == SignalingStatus.RECONNECTING ||
            signalingStatus == SignalingStatus.SERVER_UNAVAILABLE ||
            stats.route == WebRtcConnectionRoute.RECONNECTING ||
            (!telemetry.cameraOnline && !standbyOnline && accessState == "approved") -> colors.statusWarn
        stats.route == WebRtcConnectionRoute.DIRECT_P2P || stats.route == WebRtcConnectionRoute.TURN_RELAY ||
            (standbyOnline && accessState == "approved") -> colors.statusSuccess
        else -> colors.accent
    }

    val castEnabled = accessState == "approved" && CastHelper.isCastAvailable(remoteConfig?.castAppId ?: "")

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
            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                                text = buildString {
                                    append(currentRoomName.ifBlank { device.roomName })
                                    if (telemetry.batteryPercent >= 0) {
                                        append(" · Baterija ${telemetry.batteryPercent}%")
                                        if (telemetry.isCharging) append(" (punjenje)")
                                    } else {
                                        append(" · Šifrovana veza")
                                    }
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { showStatusPanel = !showStatusPanel }) {
                            Icon(
                                Icons.Rounded.Info,
                                contentDescription = "Status veze i uređaja",
                                tint = if (showStatusPanel) colors.accent else colors.textPrimary
                            )
                        }
                        IconButton(onClick = onOpenPreSleepCheck) {
                            Icon(
                                Icons.Rounded.NetworkCheck,
                                contentDescription = "Test prije spavanja",
                                tint = colors.textPrimary
                            )
                        }
                        if (castEnabled) {
                            AndroidView(factory = { ctx -> CastHelper.buildMediaRouteButton(ctx) })
                            IconButton(onClick = {
                                scope.launch {
                                    val res = BackendConfigClient.createCastSession(
                                        baseUrl = settings.resolveBackendBaseUrl(),
                                        roomId = currentRoomId,
                                        roomName = currentRoomName,
                                        actorDeviceId = localDeviceId,
                                        actorSecret = localDeviceSecret
                                    )
                                    res.onSuccess { info ->
                                        CastHelper.sendStartCastCommand(
                                            context = context,
                                            sessionInfo = info,
                                            cameraName = currentRoomName,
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

                // Multi-room quick switcher if parent has multiple rooms
                if (savedRooms.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        savedRooms.forEach { room ->
                            val isSelected = (room.roomId.isNotBlank() && room.roomId == currentRoomId) ||
                                room.roomName.equals(currentRoomName, ignoreCase = true)
                            OutlinedButton(
                                onClick = {
                                    if (!isSelected) {
                                        onSwitchRoom(room)
                                        ParentMonitorForegroundService.startOrSwitchRoom(context, room)
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, if (isSelected) colors.accent else colors.cardBorder),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (isSelected) colors.accentSoft else colors.cardSurface,
                                    contentColor = colors.textPrimary
                                )
                            ) {
                                Text(room.roomName, maxLines = 1)
                            }
                        }
                    }
                }

                // Active critical unacknowledged alert banner
                if (unacknowledgedAlerts.isNotEmpty()) {
                    val latest = unacknowledgedAlerts.last()
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                        border = BorderStroke(1.dp, colors.statusError)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.NotificationsActive, contentDescription = null, tint = colors.statusError)
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(latest.title, fontWeight = FontWeight.SemiBold, color = colors.textPrimary, style = MaterialTheme.typography.bodySmall)
                                Text(latest.body, color = colors.textSecondary, style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(onClick = {
                                NotificationHelper.acknowledgeAlert(context, latest.eventId, latest.notificationId)
                            }) {
                                Text("Potvrdi", color = colors.accent)
                            }
                        }
                    }
                }

                if (audioFocusInterrupted) {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                        border = BorderStroke(1.dp, colors.statusWarn)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Druga aplikacija ili poziv je privremeno preuzeo zvuk.",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { boundService?.restoreAudioFocus() }) {
                                Text("Vrati zvuk", color = colors.accent)
                            }
                        }
                    }
                }

                if (signalingStatus == SignalingStatus.CONNECTION_LOST || signalingStatus == SignalingStatus.SERVER_UNAVAILABLE) {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                        border = BorderStroke(1.dp, colors.statusWarn)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (signalingStatus == SignalingStatus.SERVER_UNAVAILABLE) {
                                    "Server se budi iz mirovanja. Pokušavam automatski..."
                                } else {
                                    "Veza sa sobom je prekinuta."
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { boundService?.reconnectNow() }) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Poveži")
                            }
                        }
                    }
                }

                remoteCommandError?.let { errMsg ->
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
                            Text(
                                text = errMsg,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { boundService?.clearRemoteCommandError() }) {
                                Text("U redu", color = colors.accent)
                            }
                        }
                    }
                }

                if (showStatusPanel) {
                    ConnectionStatusDetailCard(
                        context = context,
                        signalingStatus = signalingStatus,
                        stats = stats,
                        telemetry = telemetry,
                        standbyOnline = standbyOnline,
                        standbyState = standbyState,
                        remoteMicActive = remoteMicActive,
                        remoteCameraActive = remoteCameraActive,
                        lastConnectedAtMillis = lastConnectedAtMillis,
                        audioRouteLabel = audioRouteLabel
                    )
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
                    if (accessState == "approved" && track != null && boundService != null) {
                        WebRtcVideoSurface(
                            eglContext = boundService.webRtcManager.eglBase.eglBaseContext,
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
                                text = accessMessage
                                    ?: if (accessState == "approved") {
                                        when {
                                            remoteMicActive && !remoteCameraActive ->
                                                "Slušanje uživo je aktivno (kamera je ugašena)."
                                            standbyOnline && !remoteMicActive && !remoteCameraActive ->
                                                "Uređaj je u pripravnosti (PRIPRAVNOST).\nIzaberite „Slušaj uživo” ili „Kamera”."
                                            !telemetry.cameraOnline && !standbyOnline ->
                                                "Uređaj u bebinoj sobi trenutno nije povezan."
                                            else -> "Čekanje slike sa kamere..."
                                        }
                                    } else {
                                        "Čekanje slike sa kamere..."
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
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                boundService?.setSpeakerMuted(!speakerMuted)
                            }) {
                                Icon(
                                    if (speakerMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                    contentDescription = "Zvuk",
                                    tint = if (speakerMuted) colors.statusError else colors.textPrimary
                                )
                            }
                            Slider(
                                value = speakerVolume,
                                onValueChange = { boundService?.setSpeakerVolume(it) },
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.accent,
                                    activeTrackColor = colors.accent,
                                    inactiveTrackColor = colors.accentSoft
                                ),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = { boundService?.toggleSpeakerphone() },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, colors.cardBorder)
                            ) {
                                Icon(
                                    if (audioRouteLabel == "Bluetooth" || audioRouteLabel == "Slušalice") {
                                        Icons.Rounded.Headphones
                                    } else {
                                        Icons.Rounded.VolumeUp
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(audioRouteLabel, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .background(
                                    if (isTalking) colors.buttonPrimaryBg else colors.accentSoft,
                                    RoundedCornerShape(16.dp)
                                )
                                .pointerInput(accessState) {
                                    detectTapGestures(
                                        onPress = {
                                            if (accessState != "approved") return@detectTapGestures
                                            val hasMic = ContextCompat.checkSelfPermission(
                                                context,
                                                Manifest.permission.RECORD_AUDIO
                                            ) == PackageManager.PERMISSION_GRANTED
                                            if (!hasMic) {
                                                talkbackMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                return@detectTapGestures
                                            }
                                            isTalking = true
                                            boundService?.setTalkToBaby(true)
                                            try {
                                                tryAwaitRelease()
                                            } finally {
                                                isTalking = false
                                                boundService?.setTalkToBaby(false)
                                            }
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

                        if (accessState == "approved" && (standbyOnline || telemetry.cameraOnline)) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        boundService?.sendRemoteMonitorCommand(
                                            if (remoteMicActive) "stop-mic" else "start-mic"
                                        )
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (remoteMicActive) colors.statusSuccess else colors.cardBorder
                                    ),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = if (remoteMicActive) colors.accentSoft else colors.cardSurfaceSoft,
                                        contentColor = colors.textPrimary
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp)
                                ) {
                                    Icon(
                                        if (remoteMicActive) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                        tint = if (remoteMicActive) colors.statusSuccess else colors.textSecondary
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (remoteMicActive) "Zvuk ON" else "Slušaj uživo",
                                        maxLines = 1,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }

                                OutlinedButton(
                                    onClick = {
                                        boundService?.sendRemoteMonitorCommand(
                                            if (remoteCameraActive) "stop-camera" else "start-camera"
                                        )
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (remoteCameraActive) colors.statusSuccess else colors.cardBorder
                                    ),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = if (remoteCameraActive) colors.accentSoft else colors.cardSurfaceSoft,
                                        contentColor = colors.textPrimary
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp)
                                ) {
                                    Icon(
                                        if (remoteCameraActive) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                        tint = if (remoteCameraActive) colors.statusSuccess else colors.textSecondary
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (remoteCameraActive) "Kamera ON" else "Kamera",
                                        maxLines = 1,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }

                                if (remoteMicActive || remoteCameraActive) {
                                    OutlinedButton(
                                        onClick = {
                                            boundService?.sendRemoteMonitorCommand("stop-monitoring")
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, colors.statusError),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = colors.cardSurfaceSoft,
                                            contentColor = colors.statusError
                                        ),
                                        modifier = Modifier.height(40.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Stop,
                                            contentDescription = "Završi nadzor",
                                            modifier = Modifier.size(15.dp),
                                            tint = colors.statusError
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "Završi",
                                            maxLines = 1,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        enabled = accessState == "approved",
                        onClick = { boundService?.sendNightMode(!telemetry.nightMode) },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, if (telemetry.nightMode) colors.accent else colors.cardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (telemetry.nightMode) colors.accentSoft else colors.cardSurface,
                            contentColor = colors.textPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    ) {
                        Icon(Icons.Rounded.NightlightRound, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Noćni", maxLines = 1)
                    }

                    OutlinedButton(
                        enabled = accessState == "approved",
                        onClick = { showLullabyDialog = true },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            1.dp,
                            if (telemetry.lullabyPlaying || telemetry.lullabyPaused) colors.accent else colors.cardBorder
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (telemetry.lullabyPlaying || telemetry.lullabyPaused) colors.accentSoft else colors.cardSurface,
                            contentColor = colors.textPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    ) {
                        Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Uspavanka", maxLines = 1)
                    }

                    OutlinedButton(
                        enabled = accessState == "approved",
                        onClick = {
                            val next = when (selectedQuality) {
                                VideoQualityPreset.AUTO -> VideoQualityPreset.HIGH
                                VideoQualityPreset.HIGH -> VideoQualityPreset.MEDIUM
                                VideoQualityPreset.MEDIUM -> VideoQualityPreset.LOW
                                VideoQualityPreset.LOW -> VideoQualityPreset.AUTO
                                VideoQualityPreset.BATTERY_SAVER -> VideoQualityPreset.AUTO
                            }
                            boundService?.sendVideoQuality(next)
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.cardSurface,
                            contentColor = colors.textPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    ) {
                        val label = when (selectedQuality) {
                            VideoQualityPreset.HIGH -> "Visok"
                            VideoQualityPreset.MEDIUM -> "Sred."
                            VideoQualityPreset.LOW -> "Nizak"
                            VideoQualityPreset.BATTERY_SAVER -> "Šted."
                            VideoQualityPreset.AUTO -> "Auto"
                        }
                        Text(label, maxLines = 1)
                    }
                }

                Button(
                    onClick = {
                        boundService?.stopMonitoringCleanly()
                        onDisconnect()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.statusError,
                        contentColor = PureWhite
                    )
                ) {
                    Text("Zaustavi nadzor", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    if (showLullabyDialog) {
        var draftVolume by remember(telemetry.lullabyVolume) { mutableFloatStateOf(telemetry.lullabyVolume) }
        var draftTimerMinutes by remember { mutableIntStateOf(15) }
        val isActiveOnCamera = telemetry.lullabyPlaying || telemetry.lullabyPaused

        AlertDialog(
            onDismissRequest = { showLullabyDialog = false },
            containerColor = colors.cardSurface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Uspavanka na kameri")
                    if (isActiveOnCamera && telemetry.lullabyTimerRemainingSec > 0) {
                        val m = telemetry.lullabyTimerRemainingSec / 60
                        val s = telemetry.lullabyTimerRemainingSec % 60
                        Text(
                            text = "%02d:%02d".format(m, s),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.accent
                        )
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = when {
                            telemetry.lullabyPlaying -> "Trenutno svira u bebinoj sobi:"
                            telemetry.lullabyPaused -> "Uspavanka je pauzirana:"
                            else -> "Izaberite umirujući zvuk koji će svirati sa telefona u bebinoj sobi:"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    LullabyPlayer.TRACKS.forEach { track ->
                        val isTrackActive = isActiveOnCamera && telemetry.lullabyTrackId == track.id
                        OutlinedButton(
                            onClick = {
                                boundService?.sendLullabyCommand(
                                    action = "PLAY",
                                    trackId = track.id,
                                    volume = draftVolume,
                                    timerMinutes = draftTimerMinutes
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isTrackActive) colors.accent else colors.cardBorder
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isTrackActive) colors.accentSoft else Color.Transparent,
                                contentColor = colors.textPrimary
                            )
                        ) {
                            Text(track.title, color = colors.textPrimary)
                        }
                    }

                    if (isActiveOnCamera) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    boundService?.sendLullabyCommand(
                                        action = if (telemetry.lullabyPaused) "RESUME" else "PAUSE"
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.buttonPrimaryBg,
                                    contentColor = colors.buttonPrimaryFg
                                )
                            ) {
                                Icon(
                                    if (telemetry.lullabyPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (telemetry.lullabyPaused) "Nastavi" else "Pauza")
                            }
                            Button(
                                onClick = {
                                    boundService?.sendLullabyCommand(action = "STOP")
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.statusError)
                            ) {
                                Icon(
                                    Icons.Rounded.Stop,
                                    contentDescription = null,
                                    tint = PureWhite,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Zaustavi", color = PureWhite)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Jačina uspavanke u sobi: ${(draftVolume * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textPrimary
                    )
                    Slider(
                        value = draftVolume,
                        onValueChange = { draftVolume = it },
                        onValueChangeFinished = {
                            if (isActiveOnCamera) {
                                boundService?.sendLullabyCommand(action = "VOLUME", volume = draftVolume)
                            }
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accent,
                            activeTrackColor = colors.accent,
                            inactiveTrackColor = colors.accentSoft
                        )
                    )

                    Text(
                        text = "Tajmer gašenja:",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textPrimary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0 to "Stalno", 10 to "10m", 15 to "15m", 30 to "30m").forEach { (mins, lbl) ->
                            val selected = draftTimerMinutes == mins
                            OutlinedButton(
                                onClick = {
                                    draftTimerMinutes = mins
                                    if (isActiveOnCamera) {
                                        boundService?.sendLullabyCommand(action = "TIMER", timerMinutes = mins)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, if (selected) colors.accent else colors.cardBorder),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) colors.accentSoft else Color.Transparent,
                                    contentColor = colors.textPrimary
                                )
                            ) {
                                Text(lbl, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLullabyDialog = false }) {
                    Text("Zatvori", color = colors.accent)
                }
            }
        )
    }

    if (showMicPermDialog) {
        PermissionRequiredDialog(
            title = "Mikrofon za govor sa bebom",
            message = "Slušanje bebe radi i bez mikrofona. Dozvola za mikrofon je potrebna samo ako želite da koristite dugme „Govorite bebi”.",
            permanentlyDenied = micPermPermanentlyDenied,
            onRetryRequest = { talkbackMicLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            onOpenSettings = { openAppSettings(context) },
            onDismiss = { showMicPermDialog = false }
        )
    }
}

@Composable
private fun ConnectionStatusDetailCard(
    context: Context,
    signalingStatus: SignalingStatus,
    stats: WebRtcStatsSnapshot,
    telemetry: ParentCameraTelemetry,
    standbyOnline: Boolean,
    standbyState: String,
    remoteMicActive: Boolean,
    remoteCameraActive: Boolean,
    lastConnectedAtMillis: Long?,
    audioRouteLabel: String
) {
    val colors = MakiTheme.colors
    val net = EnvironmentSensors.getCurrentNetworkType(context)
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
        border = BorderStroke(1.dp, colors.cardBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "Status veze i uređaja",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            Text(
                text = "Soba: ${
                    when {
                        telemetry.cameraOnline -> "Aktivna kamera (ONLINE)"
                        standbyOnline && standbyState == "ACTIVE_MONITORING" -> "Daljinski nadzor (ONLINE)"
                        standbyOnline -> "Pripravnost (ONLINE)"
                        else -> "Offline"
                    }
                } · Mik: ${if (remoteMicActive) "ON" else "OFF"} · Kam: ${if (remoteCameraActive) "ON" else "OFF"} · Roditelj: ${
                    when (signalingStatus) {
                        SignalingStatus.CONNECTED -> "Povezano"
                        SignalingStatus.CONNECTING -> "Povezivanje"
                        SignalingStatus.RECONNECTING -> "Ponovno povezivanje"
                        SignalingStatus.SERVER_UNAVAILABLE -> "Server se pokreće"
                        SignalingStatus.CONNECTION_LOST -> "Veza prekinuta"
                        SignalingStatus.DISCONNECTED -> "Odvezano"
                    }
                }",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textPrimary
            )
            Text(
                text = "Internet: ${
                    when (net) {
                        NetworkTransportType.WIFI -> "Wi-Fi"
                        NetworkTransportType.CELLULAR -> "Mobilni (4G/5G)"
                        NetworkTransportType.OFFLINE -> "Nema interneta"
                    }
                } · Kvalitet veze: ${stats.quality.labelSr}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            Text(
                text = buildString {
                    append("WebRTC putanja: ")
                    append(
                        when (stats.route) {
                            WebRtcConnectionRoute.DIRECT_P2P -> "Direktna P2P veza"
                            WebRtcConnectionRoute.TURN_RELAY -> "TURN Relay"
                            WebRtcConnectionRoute.RECONNECTING -> "Ponovno spajanje"
                            WebRtcConnectionRoute.CONNECTING -> "Povezivanje"
                            WebRtcConnectionRoute.DISCONNECTED -> "Prekinuto"
                        }
                    )
                    stats.rttMs?.let { append(" · ${it}ms") }
                    stats.bitrateKbps?.let { append(" · ${it} kbps") }
                },
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (telemetry.batteryPercent in 1..20 && !telemetry.isCharging) Icons.Rounded.BatteryAlert else Icons.Rounded.BatteryChargingFull,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = if (telemetry.batteryPercent in 1..20 && !telemetry.isCharging) colors.statusError else colors.accent
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = buildString {
                        append("Baterija kamere: ")
                        append(if (telemetry.batteryPercent >= 0) "${telemetry.batteryPercent}%" else "nema podataka")
                        if (telemetry.isCharging) append(" (na punjaču)")
                        append(" · Režim: ${telemetry.batteryPreset}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary
                )
            }
            Text(
                text = "Odobreni gledaoci: ${telemetry.approvedViewersCount} (${telemetry.onlineViewersCount} aktivno) · Zvuk: $audioRouteLabel" +
                    (lastConnectedAtMillis?.let { " · Poslednja veza ${timeFmt.format(Date(it))}" } ?: ""),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary
            )
        }
    }
}
