package com.makibaby.sleep.ui.screens

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.view.WindowManager
import androidx.activity.ComponentActivity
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.service.BabyCameraForegroundService
import com.makibaby.sleep.signaling.SignalingStatus
import com.makibaby.sleep.ui.theme.MidnightBlue
import com.makibaby.sleep.ui.theme.SoftPastelBlue
import com.makibaby.sleep.ui.theme.SoftRoseAlert
import com.makibaby.sleep.ui.theme.WarmBeige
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBlue)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.titleMedium,
                color = WarmBeige
            )

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = Color.Black)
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
                    color = SoftPastelBlue
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { soundLevel },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp),
                    color = WarmBeige,
                    trackColor = Color(0xFF1E293B)
                )
            }

            if (otherTrustedDevices.isNotEmpty()) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B))
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = "Uređaji sa pristupom (${otherTrustedDevices.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = SoftPastelBlue
                        )
                        otherTrustedDevices.take(2).forEach { dev ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = dev.deviceName,
                                    color = WarmBeige,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { boundService?.revokeTrustedDevice(dev.deviceId) }) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "Ukloni uređaj",
                                        tint = SoftRoseAlert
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
                    OutlinedButton(
                        onClick = {
                            selectedQuality = preset
                            boundService?.webRtcManager?.updateVideoQuality(preset)
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (selectedQuality == preset) SoftPastelBlue else Color.Transparent,
                            contentColor = if (selectedQuality == preset) MidnightBlue else WarmBeige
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
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = WarmBeige)
                ) {
                    Icon(Icons.Rounded.Cameraswitch, contentDescription = null)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Okreni", maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        micEnabled = !micEnabled
                        boundService?.webRtcManager?.setLocalAudioEnabled(micEnabled)
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = WarmBeige)
                ) {
                    Icon(if (micEnabled) Icons.Rounded.Mic else Icons.Rounded.MicOff, contentDescription = null)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (micEnabled) "Mikrofon" else "Utišan", maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        nightMode = !nightMode
                        boundService?.webRtcManager?.nightVisionEnabled = nightMode
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (nightMode) SoftPastelBlue else Color.Transparent,
                        contentColor = if (nightMode) MidnightBlue else WarmBeige
                    )
                ) {
                    Icon(Icons.Rounded.NightlightRound, contentDescription = null)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Noć", maxLines = 1)
                }
            }

            OutlinedButton(
                onClick = { screenDimmed = true },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = WarmBeige)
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
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = SoftRoseAlert)
            ) {
                Text("Zaustavi kameru")
            }
        }

        if (screenDimmed) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.94f))
                    .clickable { screenDimmed = false },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Ekran zatamnjen radi uštede baterije", color = Color(0xFF475569))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Dodirnite bilo gde za povratak", color = Color(0xFF334155))
                }
            }
        }
    }
}
