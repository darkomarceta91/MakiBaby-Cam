package com.makibaby.sleep.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.Check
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
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.makibaby.sleep.data.local.PairedDevice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.ui.components.PermissionRequiredDialog
import com.makibaby.sleep.ui.components.isAnyPermissionPermanentlyDenied
import com.makibaby.sleep.ui.components.openAppSettings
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
    onStartCameraRoom: () -> Unit,
    onConnectParentToRoom: (PairedDevice) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SecureDeviceStore(context) }
    val settings = remember { store.getSettings() }
    val colors = MakiTheme.colors

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Bebina soba, 1 = Roditelj
    var roomIdentity by remember { mutableStateOf(store.getOrCreateCameraRoom()) }
    var editableRoomName by remember(roomIdentity) { mutableStateOf(roomIdentity.roomName) }
    var roomSavedHint by remember { mutableStateOf(false) }

    var savedDevices by remember { mutableStateOf(store.getPairedDevices()) }
    var manualRoomName by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val qrBitmap = remember(roomIdentity, settings.signalingUrl) {
        val payload = PairingQrPayload(
            roomName = roomIdentity.roomName,
            roomId = roomIdentity.roomId,
            deviceName = roomIdentity.roomName,
            signalingUrl = settings.signalingUrl
        )
        QrCodeUtils.generateQrBitmap(QrCodeUtils.encodePayload(payload))
    }

    fun completeParentJoin(roomName: String, roomId: String, displayName: String) {
        scope.launch {
            busy = true
            errorMessage = null
            val res = BackendConfigClient.registerDevice(
                baseUrl = store.getSettings().resolveBackendBaseUrl(),
                roomId = roomId,
                roomName = roomName,
                deviceId = store.getOrCreateDeviceId(),
                deviceSecret = store.getOrCreateDeviceSecret(),
                requestedRole = DeviceRole.PARENT_MOBILE,
                deviceName = android.os.Build.MODEL,
                isTv = false
            )
            busy = false
            res.onSuccess { reg ->
                val resolvedName = reg.roomName.ifBlank { roomName }
                val device = PairedDevice(
                    roomId = reg.roomId.ifBlank { roomId },
                    roomName = resolvedName,
                    deviceName = displayName.ifBlank { resolvedName },
                    role = "CAMERA",
                    pairedAtMillis = System.currentTimeMillis()
                )
                store.savePairedDevice(device)
                savedDevices = store.getPairedDevices()
                onConnectParentToRoom(device)
            }.onFailure { err ->
                errorMessage = err.message ?: "Povezivanje sa sobom nije uspelo."
            }
        }
    }

    var showQrCameraPermDialog by remember { mutableStateOf(false) }
    var qrPermPermanentlyDenied by remember { mutableStateOf(false) }

    val qrScannerLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@rememberLauncherForActivityResult
        val parsed = QrCodeUtils.decodePayload(raw)
        if (parsed == null) {
            errorMessage = "QR kod nije prepoznat kao MakiBaby Sleep soba."
        } else {
            if (parsed.signalingUrl.isNotBlank()) {
                store.saveSettings(settings.copy(signalingUrl = parsed.signalingUrl))
            }
            completeParentJoin(
                roomName = parsed.roomName,
                roomId = parsed.roomId,
                displayName = parsed.deviceName
            )
        }
    }

    fun launchQrScan() {
        val opts = ScanOptions().apply {
            setPrompt("Uperite kameru u QR kod na telefonu u sobi")
            setBeepEnabled(false)
            setOrientationLocked(true)
        }
        qrScannerLauncher.launch(opts)
    }

    val qrCameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchQrScan()
        } else {
            qrPermPermanentlyDenied = isAnyPermissionPermanentlyDenied(context, arrayOf(Manifest.permission.CAMERA))
            showQrCameraPermDialog = true
        }
    }

    if (showQrCameraPermDialog) {
        PermissionRequiredDialog(
            title = "Dozvola za kameru je potrebna za QR kod",
            message = "Kamera se koristi samo za skeniranje QR koda sobe. Ako ne želite da uključite kameru, naziv sobe možete uneti ručno ispod.",
            permanentlyDenied = qrPermPermanentlyDenied,
            onRetryRequest = { qrCameraPermLauncher.launch(Manifest.permission.CAMERA) },
            onOpenSettings = { openAppSettings(context) },
            onDismiss = { showQrCameraPermDialog = false }
        )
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
                        Text("Bebina soba", maxLines = 1)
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
                        Text("Roditelj", maxLines = 1)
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
                                text = "Naziv sobe i QR kod",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Roditelji traže ovu sobu po nazivu ili skeniraju QR kod, a vi na kameri odobravate pristup.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(PureWhite)
                                    .padding(12.dp)
                            ) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = "QR kod sobe",
                                    modifier = Modifier.size(204.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            OutlinedTextField(
                                value = editableRoomName,
                                onValueChange = {
                                    editableRoomName = it
                                    roomSavedHint = false
                                },
                                label = { Text("Naziv sobe") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        if (editableRoomName.trim().length >= 3) {
                                            roomIdentity = store.renameCameraRoom(editableRoomName)
                                            roomSavedHint = true
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, colors.cardBorder),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary)
                                ) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(if (roomSavedHint) "Sačuvano" else "Sačuvaj ime", maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = {
                                        roomIdentity = store.rotateCameraRoom()
                                        roomSavedHint = false
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, colors.cardBorder),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary)
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Novo ime", maxLines = 1)
                                }
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Button(
                                onClick = {
                                    if (editableRoomName.trim().length >= 3 && editableRoomName.trim() != roomIdentity.roomName) {
                                        roomIdentity = store.renameCameraRoom(editableRoomName)
                                    }
                                    onStartCameraRoom()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.buttonPrimaryBg,
                                    contentColor = colors.buttonPrimaryFg
                                )
                            ) {
                                Text("Pokreni Bebinu sobu", fontWeight = FontWeight.SemiBold)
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
                                text = "Pridružite se sobi",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary
                            )
                            Text(
                                text = "Unesite naziv sobe ili skenirajte QR kod sa kamere. Nije potrebna lozinka — vlasnik sobe će odobriti vaš uređaj.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                            Button(
                                enabled = !busy,
                                onClick = {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.CAMERA
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        launchQrScan()
                                    } else {
                                        qrCameraPermLauncher.launch(Manifest.permission.CAMERA)
                                    }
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
                                text = "Ili unesite naziv sobe ručno:",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary
                            )

                            OutlinedTextField(
                                value = manualRoomName,
                                onValueChange = { manualRoomName = it },
                                label = { Text("Naziv sobe (npr. SOBA-XXXXXX)") },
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
                                    val cleanName = manualRoomName.trim()
                                    if (cleanName.length < 3) {
                                        errorMessage = "Unesite naziv sobe (najmanje 3 znaka)."
                                    } else {
                                        completeParentJoin(
                                            roomName = cleanName,
                                            roomId = "",
                                            displayName = cleanName
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, colors.cardBorder)
                            ) {
                                Text("Zatraži pristup sobi")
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
                                text = "Sačuvane sobe",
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
                                            device.roomName,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.textPrimary
                                        )
                                        if (device.deviceName != device.roomName) {
                                            Text(
                                                device.deviceName,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = colors.textSecondary
                                            )
                                        }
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
                                        store.removePairedDevice(device.roomName)
                                        savedDevices = store.getPairedDevices()
                                    }) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "Ukloni sobu",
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
