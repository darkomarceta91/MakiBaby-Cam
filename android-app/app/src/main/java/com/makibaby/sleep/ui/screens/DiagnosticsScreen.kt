package com.makibaby.sleep.ui.screens

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.service.ParentMonitorForegroundService
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.util.CheckStatus
import com.makibaby.sleep.util.DiagnosticFixAction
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
    val colors = MakiTheme.colors

    var testing by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<DiagnosticReport?>(null) }
    var parentService by remember { mutableStateOf<ParentMonitorForegroundService?>(null) }

    // Poveži se samo ako je ParentMonitorForegroundService već aktivan (ne pokreći novi!)
    DisposableEffect(Unit) {
        val intent = Intent(context, ParentMonitorForegroundService::class.java)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                parentService = (binder as? ParentMonitorForegroundService.LocalBinder)?.getService()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                parentService = null
            }
        }
        context.bindService(intent, conn, 0)
        onDispose {
            runCatching { context.unbindService(conn) }
        }
    }

    fun runChecks() {
        scope.launch {
            testing = true
            val svc = parentService
            report = DiagnosticsHelper.runFullDiagnostics(
                context = context,
                settings = store.getSettings(),
                liveCameraTelemetry = svc?.telemetry?.value,
                liveWebRtcStats = svc?.webRtcManager?.stats?.value,
                hasLiveVideoTrack = svc?.webRtcManager?.remoteVideoTrack?.value != null
            )
            testing = false
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        runChecks()
    }

    LaunchedEffect(Unit) {
        runChecks()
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
                    title = { Text("Test prije spavanja", color = colors.textPrimary) },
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
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                report?.let { rep ->
                    val failCount = rep.items.count { it.status == CheckStatus.FAIL }
                    val warnCount = rep.items.count { it.status == CheckStatus.WARN }
                    val summaryColor = when {
                        failCount > 0 -> colors.statusError
                        warnCount > 0 -> colors.statusWarn
                        else -> colors.statusSuccess
                    }
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                        border = BorderStroke(1.dp, summaryColor.copy(alpha = 0.5f))
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = when {
                                    failCount > 0 -> "Potrebne su izmene pre spavanja ($failCount grešaka)"
                                    rep.readyForCellular -> "Sistem je spreman za Wi-Fi i 4G/5G nadzor"
                                    rep.readyForWifi -> "Spreman za Wi-Fi · Obratite pažnju na upozorenja"
                                    else -> "Proverite internet i podešavanja pre spavanja"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary
                            )
                            Text(
                                text = "Svaka stavka ispod se realno proverava na uređaju i serveru — neproverene stavke nikada nisu označene kao uspešne.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    }

                    rep.items.forEach { item ->
                        val (icon, tint) = when (item.status) {
                            CheckStatus.PASS -> Icons.Rounded.CheckCircle to colors.statusSuccess
                            CheckStatus.WARN -> Icons.Rounded.Warning to colors.statusWarn
                            CheckStatus.FAIL -> Icons.Rounded.Error to colors.statusError
                        }
                        Card(
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                            border = BorderStroke(1.dp, colors.cardBorder)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(15.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.Top) {
                                    Icon(
                                        icon,
                                        contentDescription = null,
                                        tint = tint,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.title,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.textPrimary
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = item.detail,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.textSecondary
                                        )
                                        item.fixHint?.let { hint ->
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = "Rešenje: $hint",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = tint
                                            )
                                        }
                                    }
                                }

                                if (item.fixAction != DiagnosticFixAction.NONE) {
                                    OutlinedButton(
                                        onClick = {
                                            when (item.fixAction) {
                                                DiagnosticFixAction.REQUEST_PERMISSIONS -> {
                                                    val perms = buildList {
                                                        add(Manifest.permission.CAMERA)
                                                        add(Manifest.permission.RECORD_AUDIO)
                                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                            add(Manifest.permission.POST_NOTIFICATIONS)
                                                        }
                                                    }.toTypedArray()
                                                    permissionLauncher.launch(perms)
                                                }
                                                DiagnosticFixAction.OPEN_BATTERY_SETTINGS -> {
                                                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                                        data = Uri.parse("package:${context.packageName}")
                                                    }
                                                    context.startActivity(intent)
                                                }
                                                DiagnosticFixAction.OPEN_NOTIFICATION_SETTINGS -> {
                                                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                                    }
                                                    context.startActivity(intent)
                                                }
                                                DiagnosticFixAction.OPEN_SERVER_SETTINGS -> onOpenSettings()
                                                DiagnosticFixAction.NONE -> Unit
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, tint)
                                    ) {
                                        Text(
                                            text = when (item.fixAction) {
                                                DiagnosticFixAction.REQUEST_PERMISSIONS -> "Odobri dozvole"
                                                DiagnosticFixAction.OPEN_BATTERY_SETTINGS -> "Dozvoli pozadinski rad"
                                                DiagnosticFixAction.OPEN_NOTIFICATION_SETTINGS -> "Podešavanja obaveštenja"
                                                DiagnosticFixAction.OPEN_SERVER_SETTINGS -> "Otvori Podešavanja"
                                                DiagnosticFixAction.NONE -> ""
                                            },
                                            color = tint
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = { runChecks() },
                    enabled = !testing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.buttonPrimaryBg,
                        contentColor = colors.buttonPrimaryFg
                    )
                ) {
                    if (testing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = colors.buttonPrimaryFg,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Testiranje u toku...")
                    } else {
                        Icon(Icons.Rounded.NetworkCheck, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Pokreni Test prije spavanja", fontWeight = FontWeight.SemiBold)
                    }
                }

                OutlinedButton(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.cardBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary)
                ) {
                    Text("Otvori Podešavanja")
                }
            }
        }
    }
}
