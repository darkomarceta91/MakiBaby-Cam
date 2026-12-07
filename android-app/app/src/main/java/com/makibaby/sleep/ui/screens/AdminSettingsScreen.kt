package com.makibaby.sleep.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.NetworkCheck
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.makibaby.sleep.BuildConfig
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.ui.theme.CreamCanvas
import com.makibaby.sleep.ui.theme.MidnightBlue
import com.makibaby.sleep.ui.theme.MutedSlate
import com.makibaby.sleep.ui.theme.PureWhite
import com.makibaby.sleep.ui.theme.SoftRoseAlert
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminSettingsScreen(
    isTvDevice: Boolean,
    onBack: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onRoleReset: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SecureDeviceStore(context) }

    var settings by remember { mutableStateOf(store.getSettings()) }
    var importJsonText by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    Scaffold(
        containerColor = CreamCanvas,
        topBar = {
            TopAppBar(
                title = { Text("Napredna podešavanja (Admin)") },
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
                    Text(
                        text = "Server i WebRTC parametri",
                        style = MaterialTheme.typography.titleMedium,
                        color = MidnightBlue
                    )
                    Text(
                        text = "Režim izgradnje: ${if (BuildConfig.DEBUG) "Development (DEBUG)" else "Production (RELEASE)"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MutedSlate
                    )
                    Text(
                        text = "Ugrađeni BuildConfig URL: ${BuildConfig.DEFAULT_BACKEND_URL.ifBlank { "nije podešen (čekuje produkcijski URL)" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MutedSlate
                    )
                    Text(
                        text = "Aktivni signaling: ${settings.effectiveSignalingUrl().ifBlank { "nije aktivan" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MutedSlate
                    )
                    if (BuildConfig.DEBUG) {
                        OutlinedButton(
                            onClick = {
                                val updated = settings.copy(signalingUrl = "ws://127.0.0.1:3000/ws")
                                settings = updated
                                store.saveSettings(updated)
                                statusMessage = "Podešen lokalni USB/adb reverse URL (ws://127.0.0.1:3000/ws)."
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Koristi lokalni USB server (127.0.0.1:3000)")
                        }
                    }

                    OutlinedTextField(
                        value = settings.signalingUrl,
                        onValueChange = { settings = settings.copy(signalingUrl = it) },
                        label = { Text("Override WebSocket URL (wss://.../ws)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = settings.stunUrl,
                        onValueChange = { settings = settings.copy(stunUrl = it) },
                        label = { Text("STUN server URL") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = settings.turnUrl,
                        onValueChange = { settings = settings.copy(turnUrl = it) },
                        label = { Text("Opcioni TURN override URL") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = settings.turnUsername,
                        onValueChange = { settings = settings.copy(turnUsername = it) },
                        label = { Text("TURN korisničko ime") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = settings.turnPassword,
                        onValueChange = { settings = settings.copy(turnPassword = it) },
                        label = { Text("TURN lozinka") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    Button(
                        onClick = {
                            store.saveSettings(settings)
                            statusMessage = "Admin podešavanja su sačuvana."
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = MidnightBlue)
                    ) {
                        Text("Sačuvaj server podešavanja")
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = PureWhite)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Provera servera i dijagnostika",
                        style = MaterialTheme.typography.titleMedium,
                        color = MidnightBlue
                    )
                    OutlinedButton(
                        onClick = {
                            store.saveSettings(settings)
                            scope.launch {
                                val cfg = BackendConfigClient.fetchConfig(settings.resolveBackendBaseUrl())
                                statusMessage = if (cfg != null) {
                                    "Server dostupan · TURN: ${if (cfg.turnConfigured) "OK" else "Nije podešen"} · Cast: ${if (cfg.castEnabled) "OK" else "Isključen"}"
                                } else {
                                    "Server /api/config nije dostupan."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Proveri /api/config status")
                    }

                    OutlinedButton(
                        onClick = {
                            store.saveSettings(settings)
                            onOpenDiagnostics()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.NetworkCheck, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Otvori kompletnu Dijagnostiku")
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = PureWhite)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Izvoz / Uvoz JSON konfiguracije",
                        style = MaterialTheme.typography.titleMedium,
                        color = MidnightBlue
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val json = store.exportAdminConfigJson()
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("MakiBabyConfig", json))
                                statusMessage = "JSON konfiguracija je kopirana u clipboard."
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Kopiraj JSON")
                        }
                        if (!isTvDevice) {
                            OutlinedButton(
                                onClick = {
                                    onRoleReset()
                                    statusMessage = "Sačuvana uloga uređaja je resetovana."
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Reset uloge", color = SoftRoseAlert)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = importJsonText,
                        onValueChange = { importJsonText = it },
                        label = { Text("Nalepi JSON za uvoz") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 4
                    )
                    OutlinedButton(
                        onClick = {
                            store.importAdminConfigJson(importJsonText)
                                .onSuccess {
                                    settings = it
                                    statusMessage = "Konfiguracija je uspešno uvezena."
                                }
                                .onFailure {
                                    statusMessage = "Neispravan JSON format."
                                }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Uvezi JSON konfiguraciju")
                    }
                }
            }

            statusMessage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MidnightBlue
                )
            }
        }
    }
}
