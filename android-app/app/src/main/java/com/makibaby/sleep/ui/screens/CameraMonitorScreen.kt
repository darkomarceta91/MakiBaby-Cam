package com.makibaby.sleep.ui.screens

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.service.BabyCameraForegroundService
import com.makibaby.sleep.signaling.SignalingStatus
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
import com.makibaby.sleep.webrtc.VideoQualityPreset
import org.webrtc.SurfaceViewRenderer

@Composable
fun CameraMonitorScreen(
    onStopCamera: () -> Unit
) {
    val context = LocalContext.current
    val store = remember { SecureDeviceStore(context) }
    val localDeviceId = remember { store.getOrCreateDeviceId() }

    var service by remember { mutableStateOf<BabyCameraForegroundService?>(null) }
    var micEnabled by remember { mutableStateOf(true) }
    var nightMode by remember { mutableStateOf(false) }
    var screenDimmed by remember { mutableStateOf(false) }
    var selectedQuality by remember { mutableStateOf(VideoQualityPreset.AUTO) }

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
    val signalingStatus by (boundService?.signalingClient?.status?.collectAsState()
        ?: remember { mutableStateOf(SignalingStatus.CONNECTING) })
    val parentsCount by (boundService?.connectedParentsCount?.collectAsState()
        ?: remember { mutableStateOf(0) })
    val trustedDevices by (boundService?.trustedDevices?.collectAsState()
        ?: remember { mutableStateOf(emptyList()) })
    val soundLevel by (boundService?.soundLevel?.collectAsState()
        ?: remember { mutableStateOf(0f) })
    val motionLevel by (boundService?.motionLevel?.collectAsState()
        ?: remember { mutableStateOf(0) })
    val localTrack by (boundService?.webRtcManager?.localPreviewTrack?.collectAsState()
        ?: remember { mutableStateOf(null) })

    val otherTrustedDevices = trustedDevices.filter { it.deviceId != localDeviceId && !it.revoked }

    val statusLabel = when {
        parentsCount > 0 -> "Kamera je aktivna ($parentsCount roditelj)"
        signalingStatus == SignalingStatus.CONNECTED -> "Kamera je spremna — čeka roditelja"
        else -> "Povezivanje u toku..."
    }
    val statusDotColor = when {
        parentsCount > 0 -> CalmEmeraldDark
        signalingStatus == SignalingStatus.CONNECTED -> SoftPastelBlue
        else -> WarmAmberDark
    }

    // Baby room camera stays in a calm, low-glare midnight palette day & night.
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
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(statusDotColor, CircleShape)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = LightBodyText
                )
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = Color.Black),
                border = BorderStroke(1.dp, MidnightBorder)
            ) {
                val track = localTrack
                if (boundService != null && track != null) {
                    AndroidView(
                        factory = { ctx ->
                            SurfaceViewRenderer(ctx).apply {
                                init(boundService.webRtcManager.eglBase.eglBaseContext, null)
                                setMirror(false)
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

            if (otherTrustedDevices.isNotEmpty()) {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = SoftMidnight),
                    border = BorderStroke(1.dp, MidnightBorder)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Uređaji sa pristupom (${otherTrustedDevices.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = DarkMutedText
                        )
                        otherTrustedDevices.take(2).forEach { dev ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = dev.deviceName,
                                    color = LightBodyText,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { boundService?.revokeTrustedDevice(dev.deviceId) }) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "Ukloni uređaj",
                                        tint = SoftRoseAlertDark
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
                listOf(
                    VideoQualityPreset.HIGH to "Visok",
                    VideoQualityPreset.MEDIUM to "Srednji",
                    VideoQualityPreset.LOW to "Nizak",
                    VideoQualityPreset.AUTO to "Auto"
                ).forEach { (preset, label) ->
                    val active = selectedQuality == preset
                    OutlinedButton(
                        onClick = {
                            selectedQuality = preset
                            boundService?.webRtcManager?.updateVideoQuality(preset)
                        },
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
                    context.stopService(Intent(context, BabyCameraForegroundService::class.java))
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
                    .background(Color.Black.copy(alpha = 0.95f))
                    .clickable { screenDimmed = false },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Ekran zatamnjen radi uštede baterije", color = DarkMutedText)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Dodirnite bilo gde za povratak", color = DarkMutedText.copy(alpha = 0.65f))
                }
            }
        }
    }
}
