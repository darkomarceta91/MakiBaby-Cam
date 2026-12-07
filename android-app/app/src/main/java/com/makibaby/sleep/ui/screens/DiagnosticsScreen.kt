package com.makibaby.sleep.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.ui.theme.CalmEmerald
import com.makibaby.sleep.ui.theme.CreamCanvas
import com.makibaby.sleep.ui.theme.MidnightBlue
import com.makibaby.sleep.ui.theme.MutedSlate
import com.makibaby.sleep.ui.theme.PureWhite
import com.makibaby.sleep.ui.theme.SoftRoseAlert
import com.makibaby.sleep.ui.theme.WarmAmber
import com.makibaby.sleep.ui.theme.WarmBeige
import com.makibaby.sleep.util.CheckStatus
import com.makibaby.sleep.util.DiagnosticReport
import com.makibaby.sleep.util.DiagnosticsHelper
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SecureDeviceStore(context) }

    var testing by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<DiagnosticReport?>(null) }

    fun runChecks() {
        scope.launch {
            testing = true
            report = DiagnosticsHelper.runFullDiagnostics(context, store.getSettings())
            testing = false
        }
    }

    LaunchedEffect(Unit) {
        runChecks()
    }

    Scaffold(
        containerColor = CreamCanvas,
        topBar = {
            TopAppBar(
                title = { Text("Dijagnostika veze") },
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            report?.let { rep ->
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = WarmBeige)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (rep.readyForCellular) {
                                "Sistem je spreman za Wi-Fi i 4G/5G nadzor"
                            } else if (rep.readyForWifi) {
                                "Spremno samo za Wi-Fi · Nedostaje TURN za 4G/5G"
                            } else {
                                "Potrebno je podešavanje pre korišćenja"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MidnightBlue
                        )
                        Text(
                            text = "Svaka stavka ispod se realno testira protiv vaših podešenih servera.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MutedSlate
                        )
                    }
                }

                rep.items.forEach { item ->
                    val (icon, tint) = when (item.status) {
                        CheckStatus.PASS -> Icons.Rounded.CheckCircle to CalmEmerald
                        CheckStatus.WARN -> Icons.Rounded.Warning to WarmAmber
                        CheckStatus.FAIL -> Icons.Rounded.Error to SoftRoseAlert
                    }
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = PureWhite)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, fontWeight = FontWeight.SemiBold, color = MidnightBlue)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(item.detail, style = MaterialTheme.typography.bodyMedium, color = MutedSlate)
                            }
                        }
                    }
                }
            }

            Button(
                onClick = { runChecks() },
                enabled = !testing,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = MidnightBlue)
            ) {
                if (testing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), color = PureWhite, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Testiranje u toku...")
                } else {
                    Icon(Icons.Rounded.NetworkCheck, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Testiraj vezu ponovo")
                }
            }

            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Otvori Podešavanja servera")
            }
        }
    }
}
