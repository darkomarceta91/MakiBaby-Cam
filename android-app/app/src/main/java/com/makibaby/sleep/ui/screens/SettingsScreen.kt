package com.makibaby.sleep.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.makibaby.sleep.BuildConfig
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.ui.theme.CreamCanvas
import com.makibaby.sleep.ui.theme.MidnightBlue
import com.makibaby.sleep.ui.theme.MutedSlate
import com.makibaby.sleep.ui.theme.PureWhite
import com.makibaby.sleep.ui.theme.SoftRoseAlert
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.util.DeviceRoleDetector
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    rememberedRole: DeviceRole?,
    isTvDevice: Boolean,
    onBack: () -> Unit,
    onOpenAdmin: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SecureDeviceStore(context) }
    var settings by remember { mutableStateOf(store.getSettings()) }
    var savedBanner by remember { mutableStateOf(false) }

    val pm = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager }
    val batteryOptimized = remember { !pm.isIgnoringBatteryOptimizations(context.packageName) }

    // Hidden Admin PIN state (5 taps on version footer)
    var tapCount by remember { mutableIntStateOf(0) }
    var showPinModal by remember { mutableStateOf(false) }
    var pinInput by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf<String?>(null) }
    var pinClaimMode by remember { mutableStateOf(false) }
    var pinUseRemote by remember { mutableStateOf(false) }
    var pinBusy by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = CreamCanvas,
        topBar = {
            TopAppBar(
                title = { Text("Podešavanja") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Nazad")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = PureWhite)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Zvuk i pokret", style = MaterialTheme.typography.titleMedium, color = MidnightBlue)

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Obaveštenja za zvuk", modifier = Modifier.weight(1f))
                        Switch(
                            checked = settings.soundAlertsEnabled,
                            onCheckedChange = { settings = settings.copy(soundAlertsEnabled = it) }
                        )
                    }

                    Text("Osetljivost zvuka: ${settings.soundSensitivity}%", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = settings.soundSensitivity.toFloat(),
                        onValueChange = { settings = settings.copy(soundSensitivity = it.toInt()) },
                        valueRange = 10f..95f
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Obaveštenja za pokret", modifier = Modifier.weight(1f))
                        Switch(
                            checked = settings.motionAlertsEnabled,
                            onCheckedChange = { settings = settings.copy(motionAlertsEnabled = it) }
                        )
                    }

                    Text("Osetljivost pokreta: ${settings.motionSensitivity}%", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = settings.motionSensitivity.toFloat(),
                        onValueChange = { settings = settings.copy(motionSensitivity = it.toInt()) },
                        valueRange = 10f..95f
                    )

                    Text("Pauza između obaveštenja: ${settings.alertCooldownSeconds}s", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = settings.alertCooldownSeconds.toFloat(),
                        onValueChange = { settings = settings.copy(alertCooldownSeconds = it.toInt()) },
                        valueRange = 5f..60f
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Lokalno prepoznavanje plača", modifier = Modifier.weight(1f))
                        Switch(
                            checked = settings.localCryDetectionEnabled,
                            onCheckedChange = { settings = settings.copy(localCryDetectionEnabled = it) }
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Automatski zatamni ekran kamere", modifier = Modifier.weight(1f))
                        Switch(
                            checked = settings.autoDimCameraScreen,
                            onCheckedChange = { settings = settings.copy(autoDimCameraScreen = it) }
                        )
                    }
                }
            }

            if (batteryOptimized && !isTvDevice && rememberedRole != DeviceRole.PARENT_TV) {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = PureWhite)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Rad u pozadini", style = MaterialTheme.typography.titleMedium, color = MidnightBlue)
                        Text(
                            text = if (DeviceRoleDetector.isAggressiveBatteryOem()) {
                                "Da kamera ne bi stala kada zaključate ekran, isključite štednju baterije za MakiBaby Sleep."
                            } else {
                                "Omogućite neograničen rad u pozadini za telefon koji ostaje u bebinoj sobi."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedSlate
                        )
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                context.startActivity(intent)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Dozvoli rad u pozadini")
                        }
                    }
                }
            }

            Button(
                onClick = {
                    store.saveSettings(settings)
                    savedBanner = true
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = MidnightBlue)
            ) {
                Text(if (savedBanner) "Podešavanja su sačuvana" else "Sačuvaj podešavanja")
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Subtle version footer (5 taps opens hidden PIN-protected Admin settings)
            Text(
                text = "MakiBaby Sleep v${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelSmall,
                color = MutedSlate,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        val next = tapCount + 1
                        if (next >= 5) {
                            tapCount = 0
                            pinInput = ""
                            pinError = null
                            showPinModal = true
                            scope.launch {
                                val base = settings.resolveBackendBaseUrl()
                                val remoteStatus = if (base.isNotBlank()) {
                                    BackendConfigClient.getAdminStatus(base)
                                } else null
                                if (remoteStatus != null) {
                                    pinUseRemote = true
                                    pinClaimMode = !remoteStatus.pinConfigured
                                } else {
                                    pinUseRemote = false
                                    pinClaimMode = !store.isLocalAdminPinConfigured()
                                }
                            }
                        } else {
                            tapCount = next
                        }
                    }
                    .padding(vertical = 10.dp)
            )
        }
    }

    if (showPinModal) {
        AlertDialog(
            onDismissRequest = { showPinModal = false },
            title = {
                Text(if (pinClaimMode) "Postavite administratorski PIN" else "Administratorski pristup")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (pinClaimMode) {
                            "Prvo pokretanje: postavite svoj tajni PIN (najmanje 4 znaka). Biće bezbedno šifrovan."
                        } else {
                            "Unesite administratorski PIN za pristup mrežnim i dijagnostičkim opcijama."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it },
                        label = { Text("Administrator PIN") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    pinError?.let {
                        Text(text = it, color = SoftRoseAlert, style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !pinBusy,
                    onClick = {
                        val candidate = pinInput.trim()
                        if (candidate.length < 4) {
                            pinError = "PIN mora imati najmanje 4 znaka."
                            return@Button
                        }

                        if (!pinUseRemote) {
                            val ok = if (pinClaimMode) {
                                store.claimLocalAdminPin(candidate)
                            } else {
                                store.verifyLocalAdminPin(candidate)
                            }
                            if (ok) {
                                showPinModal = false
                                onOpenAdmin()
                            } else {
                                pinError = "Neispravan administratorski PIN."
                            }
                            return@Button
                        }

                        val base = settings.resolveBackendBaseUrl()
                        scope.launch {
                            pinBusy = true
                            pinError = null
                            val res = BackendConfigClient.claimOrVerifyAdminPin(
                                baseUrl = base,
                                pin = candidate,
                                claim = pinClaimMode
                            )
                            pinBusy = false
                            res.onSuccess {
                                if (pinClaimMode && !store.isLocalAdminPinConfigured()) {
                                    store.claimLocalAdminPin(candidate)
                                }
                                showPinModal = false
                                onOpenAdmin()
                            }.onFailure { err ->
                                pinError = err.message ?: "Neispravan PIN."
                            }
                        }
                    }
                ) {
                    Text(if (pinBusy) "Provera..." else "Otključaj")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPinModal = false }) {
                    Text("Otkaži")
                }
            }
        )
    }
}
