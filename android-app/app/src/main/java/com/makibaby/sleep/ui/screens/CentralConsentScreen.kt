package com.makibaby.sleep.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.makibaby.sleep.BuildConfig
import com.makibaby.sleep.data.local.CentralConsentChoice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.service.DeviceStandbyService
import com.makibaby.sleep.ui.components.HeroSkyBackdrop
import com.makibaby.sleep.ui.components.SleepingMoonIllustration
import com.makibaby.sleep.ui.theme.MakiTheme
import kotlinx.coroutines.launch

@Composable
fun CentralConsentScreen(
    onFinished: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SecureDeviceStore(context) }
    val colors = MakiTheme.colors
    var busy by remember { mutableStateOf(false) }

    fun submitChoice(choice: CentralConsentChoice) {
        if (busy) return
        busy = true
        scope.launch {
            val settings = store.getSettings()
            val baseUrl = settings.resolveBackendBaseUrl()
            val deviceId = store.getOrCreateDeviceId()
            val deviceSecret = store.getOrCreateDeviceSecret()
            val micOk = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val camOk = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            val currentRole = store.getRegisteredRole()?.wireValue ?: "UNSELECTED"

            store.saveCentralConsentChoice(choice)
            val res = BackendConfigClient.registerCentralDevice(
                baseUrl = baseUrl,
                deviceId = deviceId,
                deviceSecret = deviceSecret,
                deviceName = Build.MODEL ?: "MakiBaby telefon",
                appVersion = BuildConfig.VERSION_NAME,
                currentRole = currentRole,
                consentStatus = choice,
                micAvailable = micOk,
                cameraAvailable = camOk
            )
            res.onSuccess { reg ->
                store.saveCentralConsentChoice(reg.consentStatus, reg.registeredAtMillis)
                store.setCentralRegistrationSynced(true)
            }.onFailure {
                store.setCentralRegistrationSynced(false)
            }

            if (choice == CentralConsentChoice.GRANTED) {
                DeviceStandbyService.ensureRunningIfEligible(context)
            } else {
                DeviceStandbyService.stopIfRunning(context)
            }
            busy = false
            onFinished()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.screenBackgroundBrush)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                HeroSkyBackdrop(
                    isDark = colors.isDark,
                    modifier = Modifier.matchParentSize()
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    SleepingMoonIllustration(
                        isDark = colors.isDark,
                        modifier = Modifier.size(120.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Pratite kako vas Bibi spava",
                        style = MaterialTheme.typography.displaySmall,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                    border = BorderStroke(1.dp, colors.cardBorder)
                ) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "„Hvala vam sto koristite aplikaciju za gledanje i slusanje spavanja vaseg malog Bibija. “",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Pritiskom na „Ok” odobravate povezivanje ovog uređaja sa vašim MakiBaby Admin nalogom i pripravnost (Always-Ready Standby) bez uključivanja kamere i mikrofona dok nadzor nije pokrenut. Pristup možete opozvati u svakom trenutku u Podešavanjima.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Button(
                    enabled = !busy,
                    onClick = { submitChoice(CentralConsentChoice.GRANTED) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.buttonPrimaryBg,
                        contentColor = colors.buttonPrimaryFg
                    )
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = colors.buttonPrimaryFg,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(
                            text = "Ok",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                OutlinedButton(
                    enabled = !busy,
                    onClick = { submitChoice(CentralConsentChoice.DECLINED) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, colors.cardBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textSecondary)
                ) {
                    Text("Ne sada — koristi samo lokalno / standardne sobe")
                }
            }
        }
    }
}
