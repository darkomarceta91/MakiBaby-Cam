package com.makibaby.sleep.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.NetworkCheck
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
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.makibaby.sleep.BuildConfig
import com.makibaby.sleep.data.local.CentralConsentChoice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.service.DeviceStandbyService
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.util.DeviceRoleDetector
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    rememberedRole: DeviceRole?,
    isTvDevice: Boolean,
    onBack: () -> Unit,
    onOpenPreSleepCheck: () -> Unit = {},
    onOpenAdmin: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SecureDeviceStore(context) }
    val colors = MakiTheme.colors
    var settings by remember { mutableStateOf(store.getSettings()) }
    var savedBanner by remember { mutableStateOf(false) }
    var centralConsent by remember { mutableStateOf(store.getCentralConsentChoice()) }
    var consentBusy by remember { mutableStateOf(false) }
    var consentMessage by remember { mutableStateOf<String?>(null) }

    val pm = remember { context.getSystemService(android.content.Context.POWER_SERVICE) as PowerManager }
    val batteryOptimized = remember { !pm.isIgnoringBatteryOptimizations(context.packageName) }

    // Hidden Admin PIN state (5 taps on version footer)
    var tapCount by remember { mutableIntStateOf(0) }
    var showPinModal by remember { mutableStateOf(false) }
    var pinInput by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf<String?>(null) }
    var pinClaimMode by remember { mutableStateOf(false) }
    var pinUseRemote by remember { mutableStateOf(false) }
    var pinBusy by remember { mutableStateOf(false) }

    val sliderColors = SliderDefaults.colors(
        thumbColor = colors.accent,
        activeTrackColor = colors.accent,
        inactiveTrackColor = colors.accentSoft
    )

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = colors.buttonPrimaryFg,
        checkedTrackColor = colors.buttonPrimaryBg,
        uncheckedThumbColor = colors.textSecondary,
        uncheckedTrackColor = colors.cardSurfaceSoft,
        uncheckedBorderColor = colors.cardBorder
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.screenBackgroundBrush)
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text("Podešavanja", color = colors.textPrimary) },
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
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenPreSleepCheck,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.cardSurfaceSoft,
                        contentColor = colors.textPrimary
                    )
                ) {
                    Icon(Icons.Rounded.NetworkCheck, contentDescription = null, tint = colors.accent)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Pokreni Test prije spavanja", fontWeight = FontWeight.SemiBold)
                }

                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                    border = BorderStroke(1.dp, colors.cardBorder)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Lokalna detekcija zvuka i pokreta",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Radi isključivo lokalno na osnovu praga jačine zvuka i promene slike (bez AI-ja i bez garancije prepoznavanja svakog zvuka).",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )

                        SettingSwitchRow("Obaveštenja za zvuk iznad praga", settings.soundAlertsEnabled, switchColors) {
                            settings = settings.copy(soundAlertsEnabled = it)
                        }
                        Text(
                            text = "Osetljivost zvuka: ${settings.soundSensitivity}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textSecondary
                        )
                        Slider(
                            value = settings.soundSensitivity.toFloat(),
                            onValueChange = { settings = settings.copy(soundSensitivity = it.toInt()) },
                            valueRange = 10f..95f,
                            colors = sliderColors
                        )

                        SettingSwitchRow("Obaveštenja za pokret", settings.motionAlertsEnabled, switchColors) {
                            settings = settings.copy(motionAlertsEnabled = it)
                        }
                        Text(
                            text = "Osetljivost pokreta: ${settings.motionSensitivity}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textSecondary
                        )
                        Slider(
                            value = settings.motionSensitivity.toFloat(),
                            onValueChange = { settings = settings.copy(motionSensitivity = it.toInt()) },
                            valueRange = 10f..95f,
                            colors = sliderColors
                        )

                        Text(
                            text = "Pauza između obaveštenja (anti-spam): ${settings.alertCooldownSeconds}s",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textSecondary
                        )
                        Slider(
                            value = settings.alertCooldownSeconds.toFloat(),
                            onValueChange = { settings = settings.copy(alertCooldownSeconds = it.toInt()) },
                            valueRange = 5f..60f,
                            colors = sliderColors
                        )

                        SettingSwitchRow("Frekventna procena povišenog tona", settings.localCryDetectionEnabled, switchColors) {
                            settings = settings.copy(localCryDetectionEnabled = it)
                        }
                        SettingSwitchRow("Automatski zatamni ekran u štednji", settings.autoDimCameraScreen, switchColors) {
                            settings = settings.copy(autoDimCameraScreen = it)
                        }
                    }
                }

                // Pametna obaveštenja bez AI-ja (Task 4)
                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                    border = BorderStroke(1.dp, colors.cardBorder)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Pametna obaveštenja i potvrda alarma",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary
                        )
                        SettingSwitchRow("Kamera prekinula vezu", settings.alertCameraDisconnected, switchColors) {
                            settings = settings.copy(alertCameraDisconnected = it)
                        }
                        SettingSwitchRow("Veza ponovo uspostavljena", settings.alertConnectionRestored, switchColors) {
                            settings = settings.copy(alertConnectionRestored = it)
                        }
                        SettingSwitchRow("Niska baterija kamere", settings.alertLowBattery, switchColors) {
                            settings = settings.copy(alertLowBattery = it)
                        }
                        Text(
                            text = "Prag niske baterije: ${settings.lowBatteryThreshold}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textSecondary
                        )
                        Slider(
                            value = settings.lowBatteryThreshold.toFloat(),
                            onValueChange = { settings = settings.copy(lowBatteryThreshold = it.toInt()) },
                            valueRange = 10f..40f,
                            colors = sliderColors
                        )
                        SettingSwitchRow("Pozadinski zvuk prekinut", settings.alertAudioInterrupted, switchColors) {
                            settings = settings.copy(alertAudioInterrupted = it)
                        }
                        SettingSwitchRow("Novi zahtev za gledanje (kamera)", settings.alertAccessRequests, switchColors) {
                            settings = settings.copy(alertAccessRequests = it)
                        }
                        SettingSwitchRow("Novi uređaj povezan (kamera)", settings.alertViewerConnected, switchColors) {
                            settings = settings.copy(alertViewerConnected = it)
                        }
                        SettingSwitchRow("Roditelj se odvezao (kamera)", settings.alertViewerLeft, switchColors) {
                            settings = settings.copy(alertViewerLeft = it)
                        }
                        SettingSwitchRow("Zvuk obaveštenja", settings.alertSoundEnabled, switchColors) {
                            settings = settings.copy(alertSoundEnabled = it)
                        }
                        SettingSwitchRow("Vibracija obaveštenja", settings.alertVibrationEnabled, switchColors) {
                            settings = settings.copy(alertVibrationEnabled = it)
                        }
                        SettingSwitchRow("Ponavljaj nepotvrđene kritične alarme", settings.repeatUnacknowledgedAlerts, switchColors) {
                            settings = settings.copy(repeatUnacknowledgedAlerts = it)
                        }
                    }
                }

                if (batteryOptimized && !isTvDevice && rememberedRole != DeviceRole.PARENT_TV) {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                        border = BorderStroke(1.dp, colors.cardBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Rad u pozadini",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary
                            )
                            Text(
                                text = if (DeviceRoleDetector.isAggressiveBatteryOem()) {
                                    "Da kamera ili roditeljski zvuk ne bi stali kada zaključate ekran, isključite štednju baterije za MakiBaby Sleep."
                                } else {
                                    "Omogućite neograničen rad u pozadini za pouzdan noćni nadzor."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                            OutlinedButton(
                                onClick = {
                                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    }
                                    context.startActivity(intent)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, colors.cardBorder),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary)
                            ) {
                                Text("Dozvoli rad u pozadini")
                            }
                        }
                    }
                }

                // Privatnost i transparentnost (Task 10)
                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                    border = BorderStroke(1.dp, colors.cardBorder)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Privatnost i bezbednost",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "• Video i zvuk se nikada ne snimaju niti čuvaju u oblaku.\n" +
                                "• Prenos je šifrovan putem WebRTC (DTLS-SRTP) veze.\n" +
                                "• Aplikacija nema reklame, analitiku praćenja ni AI servise.\n" +
                                "• Istorija spavanja i događaja ostaje isključivo lokalno u telefonu.\n" +
                                "• Pristup sobi je zaštićen ručnim odobrenjem vlasnika kamere.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                }

                if (!isTvDevice && rememberedRole != DeviceRole.PARENT_TV) {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                        border = BorderStroke(1.dp, colors.cardBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Centralni administratorski pristup (MakiBaby Admin)",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary
                            )
                            val consentLabel = when (centralConsent) {
                                CentralConsentChoice.GRANTED -> "Status: Odobren pristup"
                                CentralConsentChoice.DECLINED -> "Status: Odbijeno"
                                CentralConsentChoice.REVOKED -> "Status: Opozvano"
                                CentralConsentChoice.PENDING -> "Status: Nije odlučeno"
                            }
                            Text(
                                text = "$consentLabel · U pripravnosti su mikrofon i kamera isključeni dok ne pokrenete daljinski nadzor.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )

                            SettingSwitchRow("Always-Ready Standby pripravnost", settings.standbyEnabled, switchColors) { enabled ->
                                val updated = settings.copy(standbyEnabled = enabled)
                                settings = updated
                                store.saveSettings(updated)
                                if (enabled && centralConsent == CentralConsentChoice.GRANTED) {
                                    DeviceStandbyService.ensureRunningIfEligible(context)
                                } else {
                                    DeviceStandbyService.stopIfRunning(context)
                                }
                            }

                            val hasConsent = centralConsent == CentralConsentChoice.GRANTED
                            OutlinedButton(
                                enabled = !consentBusy,
                                onClick = {
                                    val nextChoice = if (hasConsent) CentralConsentChoice.REVOKED else CentralConsentChoice.GRANTED
                                    consentBusy = true
                                    consentMessage = null
                                    scope.launch {
                                        val baseUrl = settings.resolveBackendBaseUrl()
                                        val devId = store.getOrCreateDeviceId()
                                        val devSecret = store.getOrCreateDeviceSecret()
                                        store.saveCentralConsentChoice(nextChoice)
                                        centralConsent = nextChoice

                                        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                        val camOk = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                                        val res = if (nextChoice == CentralConsentChoice.GRANTED && !store.isCentralRegistrationSynced()) {
                                            BackendConfigClient.registerCentralDevice(
                                                baseUrl = baseUrl,
                                                deviceId = devId,
                                                deviceSecret = devSecret,
                                                deviceName = Build.MODEL ?: "MakiBaby telefon",
                                                appVersion = BuildConfig.VERSION_NAME,
                                                currentRole = rememberedRole?.wireValue ?: "UNSELECTED",
                                                consentStatus = nextChoice,
                                                micAvailable = micOk,
                                                cameraAvailable = camOk
                                            ).map { it.consentStatus }
                                        } else {
                                            BackendConfigClient.updateCentralConsent(
                                                baseUrl = baseUrl,
                                                deviceId = devId,
                                                deviceSecret = devSecret,
                                                consentStatus = nextChoice
                                            )
                                        }

                                        res.onSuccess { confirmed ->
                                            store.saveCentralConsentChoice(confirmed)
                                            store.setCentralRegistrationSynced(true)
                                            centralConsent = confirmed
                                        }

                                        if (nextChoice == CentralConsentChoice.GRANTED) {
                                            DeviceStandbyService.ensureRunningIfEligible(context)
                                            consentMessage = "Administratorski pristup je uključen."
                                        } else {
                                            DeviceStandbyService.revokeAndStop(context)
                                            consentMessage = "Administratorski pristup je odmah opozvan i veza je prekinuta."
                                        }
                                        consentBusy = false
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (hasConsent) colors.statusError.copy(alpha = 0.7f) else colors.accent
                                ),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = if (hasConsent) colors.statusError else colors.accent
                                )
                            ) {
                                Text(
                                    if (hasConsent) "Opozovi centralni pristup odmah"
                                    else "Odobri centralni pristup"
                                )
                            }

                            consentMessage?.let { msg ->
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = {
                        store.saveSettings(settings)
                        savedBanner = true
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
                    Text(
                        text = if (savedBanner) "Podešavanja su sačuvana" else "Sačuvaj podešavanja",
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Subtle version footer (5 taps opens hidden PIN-protected Admin settings)
                Text(
                    text = "MakiBaby Sleep v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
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
    }

    if (showPinModal) {
        AlertDialog(
            onDismissRequest = { showPinModal = false },
            containerColor = colors.cardSurface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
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
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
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
                        Text(
                            text = it,
                            color = colors.statusError,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !pinBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.buttonPrimaryBg,
                        contentColor = colors.buttonPrimaryFg
                    ),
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
                    Text("Otkaži", color = colors.accent)
                }
            }
        )
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    colors: androidx.compose.material3.SwitchColors,
    onCheckedChange: (Boolean) -> Unit
) {
    val maki = MakiTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            color = maki.textPrimary,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = colors
        )
    }
}
