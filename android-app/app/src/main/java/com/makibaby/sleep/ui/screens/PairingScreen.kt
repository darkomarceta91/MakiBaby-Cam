package com.makibaby.sleep.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.makibaby.sleep.data.local.PairedDevice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.ui.theme.PureWhite
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.util.PairingQrPayload
import com.makibaby.sleep.util.QrCodeUtils
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingScreen(
    onBack: () -> Unit,
    onConnectParentToRoom: (PairedDevice) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SecureDeviceStore(context) }
    val settings = remember { store.getSettings() }
    val colors = MakiTheme.colors

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Kamera QR, 1 = Roditelj skener
    var credentials by remember { mutableStateOf(store.getOrCreateCameraCredentials()) }
    var savedDevices by remember { mutableStateOf(store.getPairedDevices()) }
    var manualCode by remember { mutableStateOf("") }
    var manualToken by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val qrBitmap = remember(credentials, settings.signalingUrl) {
        val payload = PairingQrPayload(
            roomCode = credentials.first,
            authToken = credentials.second,
            deviceName = android.os.Build.MODEL,
            signalingUrl = settings.signalingUrl
        )
        QrCodeUtils.generateQrBitmap(QrCodeUtils.encodePayload(payload))
    }

    fun completeParentPairing(device: PairedDevice) {
        scope.launch {
            busy = true
            errorMessage = null
            val res = BackendConfigClient.registerDevice(
                baseUrl = store.getSettings().resolveBackendBaseUrl(),
                roomCode = device.roomCode,
                authToken = device.authToken,
                deviceId = store.getOrCreateDeviceId(),
                deviceSecret = store.getOrCreateDeviceSecret(),
                requestedRole = DeviceRole.PARENT_MOBILE,
                deviceName = android.os.Build.MODEL,
                isTv = false
            )
            busy = false
            res.onSuccess {
                store.savePairedDevice(device)
                savedDevices = store.getPairedDevices()
                onConnectParentToRoom(device)
            }.onFailure { err ->
                errorMessage = err.message ?: "Povezivanje nije uspelo."
            }
        }
    }

    val qrScannerLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@rememberLauncherForActivityResult
        val parsed = QrCodeUtils.decodePayload(raw)
        if (parsed == null) {
            errorMessage = "QR kod nije prepoznat kao MakiBaby Sleep uređaj."
        } else {
            if (parsed.signalingUrl.isNotBlank()) {
                store.saveSettings(settings.copy(signalingUrl = parsed.signalingUrl))
            }
            val device = PairedDevice(
                roomCode = parsed.roomCode,
                authToken = parsed.authToken,
                deviceName = parsed.deviceName,
                role = "CAMERA",
                pairedAtMillis = System.currentTimeMillis()
            )
            completeParentPairing(device)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.screenBackgroundBrush)
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text("Poveži uređaje", color = colors.textPrimary) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Nazad",
                                tint = colors.textPrimary
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { activeTab = 0 },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (activeTab == 0) colors.buttonPrimaryBg else colors.cardSurface,
                            contentColor = if (activeTab == 0) colors.buttonPrimaryFg else colors.textPrimary
                        )
                    ) {
                        Text("Telefon kod bebe", maxLines = 1)
                    }
                    Button(
                        onClick = { activeTab = 1 },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (activeTab == 1) colors.buttonPrimaryBg else colors.cardSurface,
                            contentColor = if (activeTab == 1) colors.buttonPrimaryFg else colors.textPrimary
                        )
                    ) {
                        Text("Moj telefon", maxLines = 1)
                    }
                }

                if (activeTab == 0) {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                        border = BorderStroke(1.dp, colors.cardBorder)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Pokažite ovaj QR kod drugom telefonu",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            // Always keep white quiet zone around QR code so scanners read reliably in Dark Mode
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(PureWhite)
                                    .padding(12.dp)
                            ) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = "QR kod za uparivanje kamere",
                                    modifier = Modifier.size(204.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Kod sobe: ${credentials.first}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedButton(
                                onClick = { credentials = store.rotateCameraCredentials() },
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, colors.cardBorder),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Napravi novi kod")
                            }
                        }
                    }
                } else {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                        border = BorderStroke(1.dp, colors.cardBorder)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "Skenirajte QR kod sa telefona u sobi",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary
                            )
                            Button(
                                enabled = !busy,
                                onClick = {
                                    val opts = ScanOptions().apply {
                                        setPrompt("Uperite kameru u QR kod na drugom telefonu")
                                        setBeepEnabled(false)
                                        setOrientationLocked(true)
                                    }
                                    qrScannerLauncher.launch(opts)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.buttonPrimaryBg,
                                    contentColor = colors.buttonPrimaryFg
                                )
                            ) {
                                Icon(Icons.Rounded.QrCodeScanner, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(if (busy) "Povezivanje..." else "Skeniraj QR kod")
                            }

                            Text(
                                text = "Ili unesite kod sobe ručno:",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary
                            )

                            OutlinedTextField(
                                value = manualCode,
                                onValueChange = { manualCode = it.uppercase() },
                                label = { Text("Kod sobe (npr. MAKI-XXXXXX)") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = manualToken,
                                onValueChange = { manualToken = it },
                                label = { Text("Sigurnosni ključ") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )

                            errorMessage?.let {
                                Text(
                                    text = it,
                                    color = colors.statusError,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }

                            OutlinedButton(
                                enabled = !busy,
                                onClick = {
                                    if (manualCode.trim().length < 4 || manualToken.trim().length < 8) {
                                        errorMessage = "Unesite važeći kod sobe i sigurnosni ključ."
                                    } else {
                                        val device = PairedDevice(
                                            roomCode = manualCode.trim(),
                                            authToken = manualToken.trim(),
                                            deviceName = "Kamera ${manualCode.trim()}",
                                            role = "CAMERA",
                                            pairedAtMillis = System.currentTimeMillis()
                                        )
                                        completeParentPairing(device)
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, colors.cardBorder)
                            ) {
                                Text("Poveži ručno")
                            }
                        }
                    }
                }

                if (savedDevices.isNotEmpty()) {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                        border = BorderStroke(1.dp, colors.cardBorder)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Sačuvani uređaji",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary
                            )
                            savedDevices.forEach { device ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(colors.cardSurfaceSoft, RoundedCornerShape(14.dp))
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            device.deviceName,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.textPrimary
                                        )
                                        Text(
                                            device.roomCode,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.textSecondary
                                        )
                                    }
                                    Button(
                                        onClick = { onConnectParentToRoom(device) },
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = colors.buttonPrimaryBg,
                                            contentColor = colors.buttonPrimaryFg
                                        )
                                    ) {
                                        Text("Gledaj")
                                    }
                                    IconButton(onClick = {
                                        store.removePairedDevice(device.roomCode)
                                        savedDevices = store.getPairedDevices()
                                    }) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "Ukloni uređaj",
                                            tint = colors.statusError
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
