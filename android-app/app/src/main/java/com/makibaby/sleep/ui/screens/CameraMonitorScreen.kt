package com.makibaby.sleep.ui.screens

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.makibaby.sleep.audio.LullabyPlaybackState
import com.makibaby.sleep.audio.LullabyPlayer
import com.makibaby.sleep.data.local.CameraPowerPreset
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.service.BabyCameraForegroundService
import com.makibaby.sleep.signaling.SignalingStatus
import com.makibaby.sleep.ui.components.WebRtcVideoSurface
import com.makibaby.sleep.ui.theme.CalmEmeraldDark
import com.makibaby.sleep.ui.theme.DarkMutedText
import com.makibaby.sleep.ui.theme.DeepMidnight
import com.makibaby.sleep.ui.theme.ElevatedMidnight
import com.makibaby.sleep.ui.theme.LightBodyText
import com.makibaby.sleep.ui.theme.MidnightBlue
import com.makibaby.sleep.ui.theme.MidnightBorder
import com.makibaby.sleep.ui.theme.SoftMidnight
import com.makibaby.sleep.ui.theme.SoftPastelBlue
import com.makibaby.sleep.ui.theme.SoftRoseAlertDark
import com.makibaby.sleep.ui.theme.WarmAmberDark
import com.makibaby.sleep.util.EnvironmentSensors
import com.makibaby.sleep.webrtc.VideoQualityPreset
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CameraMonitorScreen(
    onStopCamera: () -> Unit
) {
    val context = LocalContext.current
    val store = remember { SecureDeviceStore(context) }
    val initialRoom = remember { store.getOrCreateCameraRoom() }

    var service by remember { mutableStateOf<BabyCameraForegroundService?>(null) }
    var micEnabled by remember { mutableStateOf(true) }
    var nightMode by remember { mutableStateOf(false) }
    var screenDimmed by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameDraft by remember { mutableStateOf(initialRoom.roomName) }

    var localBattery by remember { mutableIntStateOf(EnvironmentSensors.getBatteryPercentage(context)) }
    var localCharging by remember { mutableStateOf(EnvironmentSensors.isCharging(context)) }
    var batteryOptimized by remember { mutableStateOf(!EnvironmentSensors.isIgnoringBatteryOptimizations(context)) }

    LaunchedEffect(Unit) {
        while (true) {
            localBattery = EnvironmentSensors.getBatteryPercentage(context)
            localCharging = EnvironmentSensors.isCharging(context)
            batteryOptimized = !EnvironmentSensors.isIgnoringBatteryOptimizations(context)
            delay(10_000L)
        }
    }

    DisposableEffect(Unit) {
        val window = (context as? ComponentActivity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    DisposableEffect(Unit) {
        val intent = Intent(context, BabyCameraForegroundService::class.java)
        ContextCompat.startForegroundService(context, intent)

        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = (binder as? BabyCameraForegroundService.LocalBinder)?.getService()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
            }
        }
        context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        onDispose {
            context.unbindService(connection)
        }
    }

    val boundService = service
    val roomName by (boundService?.roomName?.collectAsState()
        ?: remember { mutableStateOf(initialRoom.roomName) })
    val signalingStatus by (boundService?.signalingClient?.status?.collectAsState()
        ?: remember { mutableStateOf(SignalingStatus.CONNECTING) })
    val lastSignalingErr by (boundService?.signalingClient?.lastErrorMessage?.collectAsState()
        ?: remember { mutableStateOf<String?>(null) })
    val parentsCount by (boundService?.connectedParentsCount?.collectAsState()
        ?: remember { mutableStateOf(0) })
    val connectedViewers by (boundService?.connectedViewers?.collectAsState()
        ?: remember { mutableStateOf(emptyList()) })
    val pendingRequests by (boundService?.pendingRequests?.collectAsState()
        ?: remember { mutableStateOf(emptyList()) })
    val blockedDevices by (boundService?.blockedDevices?.collectAsState()
        ?: remember { mutableStateOf(emptyList()) })
    val roomError by (boundService?.roomError?.collectAsState()
        ?: remember { mutableStateOf<String?>(null) })
    val soundLevel by (boundService?.soundLevel?.collectAsState()
        ?: remember { mutableStateOf(0f) })
    val motionLevel by (boundService?.motionLevel?.collectAsState()
        ?: remember { mutableStateOf(0) })
    val localTrack by (boundService?.webRtcManager?.localPreviewTrack?.collectAsState()
        ?: remember { mutableStateOf(null) })
    val powerPreset by (boundService?.powerPreset?.collectAsState()
        ?: remember { mutableStateOf(CameraPowerPreset.NORMAL) })
    val selectedQuality by (boundService?.activeVideoQuality?.collectAsState()
        ?: remember { mutableStateOf(VideoQualityPreset.AUTO) })
    val lullabyState by (boundService?.lullabyPlayer?.state?.collectAsState()
        ?: remember { mutableStateOf(LullabyPlaybackState()) })

    LaunchedEffect(powerPreset) {
        if (powerPreset == CameraPowerPreset.BATTERY_SAVER && store.getSettings().autoDimCameraScreen) {
            screenDimmed = true
        }
    }

    val statusLabel = when {
        signalingStatus == SignalingStatus.SERVER_UNAVAILABLE -> "Server se pokreće..."
        signalingStatus == SignalingStatus.CONNECTION_LOST -> "Veza sa serverom prekinuta"
        signalingStatus == SignalingStatus.RECONNECTING -> "Ponovno povezivanje..."
        parentsCount > 0 -> "Povezano · Soba aktivna ($parentsCount gleda)"
        signalingStatus == SignalingStatus.CONNECTED -> "Kamera je spremna — čeka roditelja"
        else -> "Povezivanje u toku..."
    }
    val statusDotColor = when {
        signalingStatus == SignalingStatus.CONNECTION_LOST -> SoftRoseAlertDark
        signalingStatus == SignalingStatus.RECONNECTING || signalingStatus == SignalingStatus.SERVER_UNAVAILABLE -> WarmAmberDark
        parentsCount > 0 -> CalmEmeraldDark
        signalingStatus == SignalingStatus.CONNECTED -> SoftPastelBlue
        else -> WarmAmberDark
    }

    val nurseryBrush = remember {
        Brush.verticalGradient(
            listOf(DeepMidnight, MidnightBlue, Color(0xFF0E1B3A))
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(nurseryBrush)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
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
                            text = statusLabel,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = LightBodyText
                        )
                        Text(
                            text = "Soba: ${roomName.ifBlank { initialRoom.roomName }} · Baterija $localBattery%${if (localCharging) " (punjenje)" else ""}",
                            style = MaterialTheme.typography.labelMedium,
                            color = SoftPastelBlue
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        renameDraft = roomName.ifBlank { initialRoom.roomName }
                        boundService?.clearRoomError()
                        showRenameDialog = true
                    },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MidnightBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = SoftMidnight,
                        contentColor = LightBodyText
                    )
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Preimenuj", maxLines = 1)
                }
            }

            if (signalingStatus == SignalingStatus.CONNECTION_LOST || signalingStatus == SignalingStatus.SERVER_UNAVAILABLE) {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = ElevatedMidnight),
                    border = BorderStroke(1.dp, WarmAmberDark)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = lastSignalingErr ?: "Veza je privremeno prekinuta.",
                            color = LightBodyText,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { boundService?.signalingClient?.triggerImmediateReconnect() }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = SoftPastelBlue, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Poveži", color = SoftPastelBlue)
                        }
                    }
                }
            }

            if (batteryOptimized) {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = SoftMidnight),
                    border = BorderStroke(1.dp, WarmAmberDark.copy(alpha = 0.7f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, tint = WarmAmberDark)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Android optimizacija baterije može prekinuti kameru kada se ekran zaključa.",
                            color = DarkMutedText,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            context.startActivity(intent)
                        }) {
                            Text("Izuzmi", color = SoftPastelBlue)
                        }
                    }
                }
            }

            roomError?.let { err ->
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = SoftMidnight),
                    border = BorderStroke(1.dp, SoftRoseAlertDark)
                ) {
                    Text(
                        text = err,
                        color = SoftRoseAlertDark,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = Color.Black),
                border = BorderStroke(1.dp, MidnightBorder)
            ) {
                val track = localTrack
                if (boundService != null && track != null) {
                    WebRtcVideoSurface(
                        eglContext = boundService.webRtcManager.eglBase.eglBaseContext,
                        videoTrack = track,
                        mirror = false,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Pokretanje kamere...", color = SoftPastelBlue)
                    }
                }
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Zvuk u sobi · Pokret: $motionLevel%",
                    style = MaterialTheme.typography.labelMedium,
                    color = DarkMutedText
                )
                Spacer(modifier = Modifier.height(6.dp))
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

            // Zahtevi za pristup (Approval / Reject)
            if (pendingRequests.isNotEmpty()) {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = ElevatedMidnight),
                    border = BorderStroke(1.dp, WarmAmberDark)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Novi zahtevi za gledanje (${pendingRequests.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = WarmAmberDark
                        )
                        pendingRequests.forEach { req ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(SoftMidnight, RoundedCornerShape(12.dp))
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                DeviceTypeIcon(req.deviceType, req.role)
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = req.deviceName,
                                        color = LightBodyText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = formatDeviceTypeLabel(req.deviceType, req.role),
                                        color = DarkMutedText,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                IconButton(onClick = { boundService?.approveViewer(req.deviceId) }) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = "Odobri",
                                        tint = CalmEmeraldDark
                                    )
                                }
                                IconButton(onClick = { boundService?.rejectViewer(req.deviceId) }) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "Odbij",
                                        tint = SoftRoseAlertDark
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Povezani uređaji / Ko gleda (Owner-only viewer management)
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = SoftMidnight),
                border = BorderStroke(1.dp, MidnightBorder)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Group,
                            contentDescription = null,
                            tint = SoftPastelBlue,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Ko gleda / Povezani uređaji (${connectedViewers.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = LightBodyText
                        )
                    }

                    if (connectedViewers.isEmpty()) {
                        Text(
                            text = "Još nema odobrenih uređaja u ovoj sobi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = DarkMutedText
                        )
                    } else {
                        connectedViewers.forEach { viewer ->
                            val statusText = buildString {
                                append(formatDeviceTypeLabel(viewer.deviceType, viewer.role))
                                append(" · ")
                                append(if (viewer.watching) "Gleda uživo" else "Prekinuta veza")
                                viewer.connectedAtMillis?.let { ts ->
                                    if (viewer.online) {
                                        append(" od ")
                                        append(formatClockTime(ts))
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(ElevatedMidnight, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .background(
                                            if (viewer.online) CalmEmeraldDark else DarkMutedText,
                                            CircleShape
                                        )
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                DeviceTypeIcon(viewer.deviceType, viewer.role)
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = viewer.deviceName,
                                        color = LightBodyText,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = statusText,
                                        color = DarkMutedText,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                IconButton(onClick = { boundService?.revokeTrustedDevice(viewer.deviceId) }) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "Ukloni pristup",
                                        tint = WarmAmberDark
                                    )
                                }
                                IconButton(onClick = { boundService?.blockDevice(viewer.deviceId) }) {
                                    Icon(
                                        Icons.Rounded.Block,
                                        contentDescription = "Blokiraj uređaj",
                                        tint = SoftRoseAlertDark
                                    )
                                }
                            }
                        }
                    }

                    if (blockedDevices.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Blokirani uređaji (${blockedDevices.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = SoftRoseAlertDark,
                            fontWeight = FontWeight.SemiBold
                        )
                        blockedDevices.forEach { blocked ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(ElevatedMidnight, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                DeviceTypeIcon(blocked.deviceType, blocked.role)
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = blocked.deviceName,
                                        color = LightBodyText,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        text = "${formatDeviceTypeLabel(blocked.deviceType, blocked.role)} · Blokiran",
                                        color = DarkMutedText,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                TextButton(onClick = { boundService?.unblockDevice(blocked.deviceId) }) {
                                    Text("Odblokiraj", color = SoftPastelBlue)
                                }
                            }
                        }
                    }
                }
            }

            // Režim rada i štednja baterije (Task 8)
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = SoftMidnight),
                border = BorderStroke(1.dp, MidnightBorder)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.BatterySaver,
                            contentDescription = null,
                            tint = SoftPastelBlue,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Režim baterije i mreže",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = LightBodyText
                        )
                    }
                    Text(
                        text = powerPreset.descSr,
                        style = MaterialTheme.typography.labelSmall,
                        color = DarkMutedText
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            CameraPowerPreset.NORMAL to "Normalno",
                            CameraPowerPreset.BATTERY_SAVER to "Štednja",
                            CameraPowerPreset.WEAK_INTERNET to "Slab net"
                        ).forEach { (preset, shortLabel) ->
                            val selected = powerPreset == preset
                            OutlinedButton(
                                onClick = { boundService?.applyPowerPreset(preset, persist = true) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, if (selected) SoftPastelBlue else MidnightBorder),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) SoftPastelBlue else ElevatedMidnight,
                                    contentColor = if (selected) DeepMidnight else LightBodyText
                                )
                            ) {
                                Text(shortLabel, maxLines = 1)
                            }
                        }
                    }
                }
            }

            // Uspavanke i umirujući zvuci (Task 7)
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = SoftMidnight),
                border = BorderStroke(1.dp, MidnightBorder)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = SoftPastelBlue,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Uspavanke i zvuci u sobi",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = LightBodyText
                            )
                        }
                        if (lullabyState.isPlaying && lullabyState.remainingSeconds > 0) {
                            val min = lullabyState.remainingSeconds / 60
                            val sec = lullabyState.remainingSeconds % 60
                            Text(
                                text = "%02d:%02d".format(min, sec),
                                style = MaterialTheme.typography.labelMedium,
                                color = CalmEmeraldDark
                            )
                        }
                    }

                    LullabyPlayer.TRACKS.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            pair.forEach { track ->
                                val selected = lullabyState.trackId == track.id
                                OutlinedButton(
                                    onClick = {
                                        boundService?.lullabyPlayer?.play(
                                            trackId = track.id,
                                            volume = lullabyState.volume,
                                            timerMinutes = lullabyState.timerMinutes
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, if (selected) SoftPastelBlue else MidnightBorder),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = if (selected) ElevatedMidnight else SoftMidnight,
                                        contentColor = if (selected) SoftPastelBlue else LightBodyText
                                    )
                                ) {
                                    Text(track.title, maxLines = 1)
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                val player = boundService?.lullabyPlayer ?: return@Button
                                when {
                                    !lullabyState.isPlaying -> player.play()
                                    lullabyState.isPaused -> player.resume()
                                    else -> player.pause()
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SoftPastelBlue,
                                contentColor = DeepMidnight
                            )
                        ) {
                            Icon(
                                if (lullabyState.isPlaying && !lullabyState.isPaused) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                when {
                                    !lullabyState.isPlaying -> "Pusti"
                                    lullabyState.isPaused -> "Nastavi"
                                    else -> "Pauza"
                                }
                            )
                        }
                        if (lullabyState.isPlaying) {
                            OutlinedButton(
                                onClick = { boundService?.lullabyPlayer?.stop() },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, SoftRoseAlertDark)
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, tint = SoftRoseAlertDark, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Zaustavi", color = SoftRoseAlertDark)
                            }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Text("Jačina ${(lullabyState.volume * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = DarkMutedText)
                    }

                    Slider(
                        value = lullabyState.volume,
                        onValueChange = { boundService?.lullabyPlayer?.setVolume(it) },
                        colors = SliderDefaults.colors(
                            thumbColor = SoftPastelBlue,
                            activeTrackColor = SoftPastelBlue,
                            inactiveTrackColor = ElevatedMidnight
                        )
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0 to "Stalno", 10 to "10m", 20 to "20m", 45 to "45m").forEach { (mins, lbl) ->
                            val selected = lullabyState.timerMinutes == mins
                            OutlinedButton(
                                onClick = { boundService?.lullabyPlayer?.setTimerMinutes(mins) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, if (selected) SoftPastelBlue else MidnightBorder),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) ElevatedMidnight else Color.Transparent,
                                    contentColor = if (selected) SoftPastelBlue else DarkMutedText
                                )
                            ) {
                                Text(lbl, maxLines = 1)
                            }
                        }
                    }

                    Text(
                        text = "Napomena: Uspavanka svira sa zvučnika ovog telefona. Roditelj može čuti tihi ton uspavanke preko mikrofona kamere.",
                        style = MaterialTheme.typography.labelSmall,
                        color = DarkMutedText
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    VideoQualityPreset.HIGH to "Visok",
                    VideoQualityPreset.MEDIUM to "Srednji",
                    VideoQualityPreset.LOW to "Nizak",
                    VideoQualityPreset.AUTO to "Auto"
                ).forEach { (preset, label) ->
                    val active = selectedQuality == preset
                    OutlinedButton(
                        onClick = { boundService?.setManualVideoQuality(preset) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, if (active) SoftPastelBlue else MidnightBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (active) SoftPastelBlue else ElevatedMidnight,
                            contentColor = if (active) DeepMidnight else LightBodyText
                        )
                    ) {
                        Text(label, maxLines = 1)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { boundService?.webRtcManager?.switchCamera() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MidnightBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = SoftMidnight,
                        contentColor = LightBodyText
                    )
                ) {
                    Icon(Icons.Rounded.Cameraswitch, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Okreni", maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        micEnabled = !micEnabled
                        boundService?.webRtcManager?.setLocalAudioEnabled(micEnabled)
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, if (micEnabled) MidnightBorder else SoftRoseAlertDark),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = SoftMidnight,
                        contentColor = if (micEnabled) LightBodyText else SoftRoseAlertDark
                    )
                ) {
                    Icon(
                        if (micEnabled) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (micEnabled) "Mikrofon" else "Utišan", maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        nightMode = !nightMode
                        boundService?.webRtcManager?.nightVisionEnabled = nightMode
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, if (nightMode) SoftPastelBlue else MidnightBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (nightMode) SoftPastelBlue else SoftMidnight,
                        contentColor = if (nightMode) DeepMidnight else LightBodyText
                    )
                ) {
                    Icon(Icons.Rounded.NightlightRound, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Noć", maxLines = 1)
                }
            }

            OutlinedButton(
                onClick = { screenDimmed = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MidnightBorder),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = SoftMidnight,
                    contentColor = LightBodyText
                )
            ) {
                Icon(Icons.Rounded.BrightnessLow, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Zatamni ekran radi uštede baterije")
            }

            Button(
                onClick = {
                    val svc = boundService
                    if (svc != null) {
                        svc.stopCameraCleanly()
                    } else {
                        context.stopService(Intent(context, BabyCameraForegroundService::class.java))
                    }
                    onStopCamera()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SoftRoseAlertDark,
                    contentColor = DeepMidnight
                )
            ) {
                Text("Zaustavi kameru", fontWeight = FontWeight.SemiBold)
            }
        }

        if (screenDimmed) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.96f))
                    .clickable { screenDimmed = false },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Ekran zatamnjen radi uštede baterije", color = DarkMutedText)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Kamera i zvuk rade u pozadini · Baterija $localBattery%",
                        color = DarkMutedText.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Dodirnite bilo gde za povratak", color = DarkMutedText.copy(alpha = 0.65f))
                }
            }
        }

        if (showRenameDialog) {
            AlertDialog(
                onDismissRequest = { showRenameDialog = false },
                containerColor = SoftMidnight,
                titleContentColor = LightBodyText,
                textContentColor = DarkMutedText,
                title = { Text("Preimenuj sobu") },
                text = {
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it },
                        label = { Text("Novi naziv sobe") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            if (renameDraft.trim().length >= 3) {
                                boundService?.renameRoom(renameDraft.trim())
                                showRenameDialog = false
                            }
                        }
                    ) {
                        Text("Sačuvaj")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showRenameDialog = false }) {
                        Text("Otkaži", color = SoftPastelBlue)
                    }
                }
            )
        }
    }
}

@Composable
private fun DeviceTypeIcon(deviceType: String, role: String) {
    val isTv = role == "PARENT_TV" || role == "CAST_RECEIVER" || deviceType.contains("TV") || deviceType.contains("CAST")
    Icon(
        imageVector = if (isTv) Icons.Rounded.Tv else Icons.Rounded.Smartphone,
        contentDescription = null,
        tint = SoftPastelBlue,
        modifier = Modifier.size(18.dp)
    )
}

private fun formatDeviceTypeLabel(deviceType: String, role: String): String {
    return when {
        role == "CAST_RECEIVER" || deviceType == "CAST_RECEIVER" -> "Google Cast TV"
        role == "PARENT_TV" || deviceType == "ANDROID_TV" -> "Android TV"
        deviceType == "WEB_BROWSER" -> "Veb pregledač"
        else -> "Android telefon"
    }
}

private fun formatClockTime(millis: Long): String {
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
}
