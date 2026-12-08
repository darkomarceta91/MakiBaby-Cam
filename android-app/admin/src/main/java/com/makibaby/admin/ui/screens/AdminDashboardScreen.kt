package com.makibaby.admin.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.makibaby.admin.data.AdminStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.data.remote.CentralDeviceSummary
import com.makibaby.sleep.signaling.SignalingClient
import com.makibaby.sleep.signaling.SignalingStatus
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.ui.theme.PureWhite
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class DeviceFilter(val wireValue: String, val labelSr: String) {
    ALL("all", "Svi"),
    ONLINE("online", "Online"),
    STANDBY("standby", "Pripravnost"),
    ACTIVE("active", "Aktivan nadzor"),
    OFFLINE("offline", "Offline")
}

@Composable
fun AdminDashboardScreen(
    onOpenDeviceMonitor: (String) -> Unit,
    onSessionExpiredOrLoggedOut: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { AdminStore(context) }
    val colors = MakiTheme.colors

    val signalingClient = remember { SignalingClient(scope, pingIntervalSeconds = 25L) }
    val signalingStatus by signalingClient.status.collectAsState()

    var devices by remember { mutableStateOf<List<CentralDeviceSummary>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(DeviceFilter.ALL) }
    var bannerMessage by remember { mutableStateOf<String?>(null) }

    var renameTarget by remember { mutableStateOf<CentralDeviceSummary?>(null) }
    var revokeTarget by remember { mutableStateOf<CentralDeviceSummary?>(null) }
    var confirmRevokeSessions by remember { mutableStateOf(false) }

    val baseUrl = remember { store.resolveBaseUrl() }
    val token = remember { store.getToken() }
    val peerId = remember { store.getOrCreatePeerId() }
    val adminUsername = remember { store.getUsername() }

    fun loadDevicesHttp() {
        scope.launch {
            isLoading = true
            val res = BackendConfigClient.adminListDevices(
                baseUrl = baseUrl,
                token = token,
                filter = "all",
                query = ""
            )
            res.onSuccess { resp ->
                devices = resp.devices
            }.onFailure { err ->
                val msg = err.message ?: ""
                if (msg.contains("istekla", ignoreCase = true) || msg.contains("važeća", ignoreCase = true)) {
                    store.clearSession()
                    onSessionExpiredOrLoggedOut()
                    return@onFailure
                }
                bannerMessage = err.message
            }
            isLoading = false
        }
    }

    LaunchedEffect(token) {
        if (token.isBlank()) {
            onSessionExpiredOrLoggedOut()
            return@LaunchedEffect
        }
        val remoteCfg = BackendConfigClient.fetchConfig(baseUrl)
        val wsUrl = remoteCfg?.signalingWsUrl?.takeIf { it.isNotBlank() } ?: store.resolveWsUrl()
        signalingClient.connectAdmin(wsUrl, token, peerId)
        loadDevicesHttp()
    }

    LaunchedEffect(signalingClient) {
        signalingClient.events.collect { msg ->
            when (msg.optString("type")) {
                "admin-joined", "admin-devices-snapshot", "central-devices-updated" -> {
                    val arr = msg.optJSONArray("devices")
                    if (arr != null) {
                        val parsed = mutableListOf<CentralDeviceSummary>()
                        for (i in 0 until arr.length()) {
                            parsed.add(BackendConfigClient.parseCentralDeviceJson(arr.getJSONObject(i)))
                        }
                        devices = parsed
                        isLoading = false
                    } else {
                        msg.optJSONObject("device")?.let { devObj ->
                            val updated = BackendConfigClient.parseCentralDeviceJson(devObj)
                            val consentGranted = updated.consentStatus.wireValue == "granted"
                            val mutable = devices.toMutableList()
                            val idx = mutable.indexOfFirst { it.deviceId == updated.deviceId }
                            if (!consentGranted) {
                                if (idx >= 0) mutable.removeAt(idx)
                            } else if (idx >= 0) {
                                mutable[idx] = updated
                            } else {
                                mutable.add(0, updated)
                            }
                            devices = mutable
                        }
                    }
                }
                "admin-session-revoked" -> {
                    store.clearSession()
                    onSessionExpiredOrLoggedOut()
                }
                "error" -> {
                    if (msg.optString("code") == "ADMIN_UNAUTHORIZED") {
                        store.clearSession()
                        onSessionExpiredOrLoggedOut()
                    }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            signalingClient.disconnect()
        }
    }

    val filteredDevices = remember(devices, selectedFilter, searchQuery) {
        val q = searchQuery.trim().lowercase()
        devices.filter { dev ->
            val matchesFilter = when (selectedFilter) {
                DeviceFilter.ALL -> true
                DeviceFilter.ONLINE -> dev.online
                DeviceFilter.STANDBY -> dev.online && dev.standbyState == "STANDBY"
                DeviceFilter.ACTIVE -> dev.online && dev.standbyState == "ACTIVE_MONITORING"
                DeviceFilter.OFFLINE -> !dev.online
            }
            val matchesQuery = q.isBlank() ||
                dev.deviceName.lowercase().contains(q) ||
                dev.deviceId.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }

    val onlineCount = devices.count { it.online }
    val standbyCount = devices.count { it.online && it.standbyState == "STANDBY" }
    val activeCount = devices.count { it.online && it.standbyState == "ACTIVE_MONITORING" }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.screenBackgroundBrush)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "MakiBaby Admin",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    if (signalingStatus == SignalingStatus.CONNECTED) colors.statusSuccess else colors.statusWarn,
                                    CircleShape
                                )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Admin: $adminUsername · ${
                                when (signalingStatus) {
                                    SignalingStatus.CONNECTED -> "Uživo povezano"
                                    SignalingStatus.RECONNECTING -> "Ponovno spajanje..."
                                    SignalingStatus.SERVER_UNAVAILABLE -> "Server se budi..."
                                    else -> "Povezivanje..."
                                }
                            }",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textSecondary
                        )
                    }
                }

                Row {
                    IconButton(onClick = { loadDevicesHttp() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Osveži listu", tint = colors.textPrimary)
                    }
                    IconButton(onClick = { confirmRevokeSessions = true }) {
                        Icon(Icons.Rounded.Security, contentDescription = "Opozovi ostale sesije", tint = colors.textPrimary)
                    }
                    IconButton(onClick = {
                        scope.launch {
                            BackendConfigClient.adminLogout(baseUrl, token)
                            store.clearSession()
                            onSessionExpiredOrLoggedOut()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = "Odjava", tint = colors.statusError)
                    }
                }
            }

            // Summary KPI Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SummaryStatChip("Ukupno", devices.size.toString(), colors.accent, Modifier.weight(1f))
                SummaryStatChip("Online", onlineCount.toString(), colors.statusSuccess, Modifier.weight(1f))
                SummaryStatChip("Pripravnost", standbyCount.toString(), colors.accent, Modifier.weight(1f))
                SummaryStatChip("Nadzor", activeCount.toString(), colors.statusWarn, Modifier.weight(1f))
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Pretraži po nazivu ili ID-u uređaja") },
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DeviceFilter.entries.forEach { filter ->
                    val selected = filter == selectedFilter
                    OutlinedButton(
                        onClick = { selectedFilter = filter },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, if (selected) colors.accent else colors.cardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (selected) colors.accentSoft else colors.cardSurface,
                            contentColor = colors.textPrimary
                        )
                    ) {
                        Text(filter.labelSr, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            bannerMessage?.let { msg ->
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                    border = BorderStroke(1.dp, colors.accent)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = colors.textPrimary, modifier = Modifier.weight(1f))
                        TextButton(onClick = { bannerMessage = null }) {
                            Text("Zatvori", color = colors.accent)
                        }
                    }
                }
            }

            if (isLoading && devices.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (filteredDevices.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                        border = BorderStroke(1.dp, colors.cardBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, tint = colors.accent, modifier = Modifier.size(34.dp))
                            Text(
                                text = "Nema uređaja za izabrani filter",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                            Text(
                                text = "Ovde se prikazuju samo uređaji na kojima je korisnik odobrio saglasnost u MakiBaby Sleep aplikaciji.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredDevices, key = { it.deviceId }) { dev ->
                        CentralDeviceCard(
                            device = dev,
                            onOpen = { onOpenDeviceMonitor(dev.deviceId) },
                            onRename = { renameTarget = dev },
                            onRevoke = { revokeTarget = dev }
                        )
                    }
                }
            }
        }
    }

    renameTarget?.let { target ->
        var draftName by remember(target.deviceId) { mutableStateOf(target.deviceName) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = colors.cardSurface,
            titleContentColor = colors.textPrimary,
            title = { Text("Preimenuj uređaj") },
            text = {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it },
                    label = { Text("Naziv uređaja") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = draftName.trim()
                    if (clean.length >= 2) {
                        scope.launch {
                            BackendConfigClient.adminRenameDevice(baseUrl, token, target.deviceId, clean)
                                .onSuccess { updated ->
                                    devices = devices.map { if (it.deviceId == updated.deviceId) updated else it }
                                }
                                .onFailure { err -> bannerMessage = err.message }
                        }
                    }
                    renameTarget = null
                }) {
                    Text("Sačuvaj", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Otkaži") }
            }
        )
    }

    revokeTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { revokeTarget = null },
            containerColor = colors.cardSurface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Opozvati ovlašćenje?") },
            text = {
                Text("Uređaj „${target.deviceName}” će biti uklonjen sa administratorske liste i trenutni nadzor će biti prekinut.")
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        BackendConfigClient.adminRevokeDevice(baseUrl, token, target.deviceId)
                            .onSuccess {
                                devices = devices.filterNot { it.deviceId == target.deviceId }
                                bannerMessage = "Ovlašćenje za uređaj je opozvano."
                            }
                            .onFailure { err -> bannerMessage = err.message }
                    }
                    revokeTarget = null
                }) {
                    Text("Opozovi", color = colors.statusError)
                }
            },
            dismissButton = {
                TextButton(onClick = { revokeTarget = null }) { Text("Otkaži") }
            }
        )
    }

    if (confirmRevokeSessions) {
        AlertDialog(
            onDismissRequest = { confirmRevokeSessions = false },
            containerColor = colors.cardSurface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Opozovi ostale admin sesije?") },
            text = {
                Text("Svi drugi prijavljeni administratori biće odjavljeni odmah, dok vaša trenutna sesija ostaje aktivna.")
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        BackendConfigClient.adminRevokeOtherSessions(baseUrl, token, revokeAll = false)
                            .onSuccess { count ->
                                bannerMessage = if (count > 0) {
                                    "Opozvano ostalih sesija: $count"
                                } else {
                                    "Nema drugih aktivnih administratorskih sesija."
                                }
                            }
                            .onFailure { err -> bannerMessage = err.message }
                    }
                    confirmRevokeSessions = false
                }) {
                    Text("Opozovi", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRevokeSessions = false }) { Text("Otkaži") }
            }
        )
    }
}

@Composable
private fun SummaryStatChip(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    val colors = MakiTheme.colors
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
        border = BorderStroke(1.dp, colors.cardBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = valueColor)
            Text(label, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1)
        }
    }
}

@Composable
private fun CentralDeviceCard(
    device: CentralDeviceSummary,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onRevoke: () -> Unit
) {
    val colors = MakiTheme.colors
    val timeFmt = remember { SimpleDateFormat("dd.MM. HH:mm", Locale.getDefault()) }

    val stateBadgeText = when {
        !device.online -> "OFFLINE"
        device.standbyState == "ACTIVE_MONITORING" -> "AKTIVAN NADZOR"
        else -> "PRIPRAVNOST"
    }
    val stateColor = when {
        !device.online -> colors.statusError
        device.standbyState == "ACTIVE_MONITORING" -> colors.statusWarn
        else -> colors.statusSuccess
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen() },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
        border = BorderStroke(1.dp, if (device.online) colors.cardBorder else colors.cardBorder.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(11.dp)
                        .background(stateColor, CircleShape)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.deviceName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "$stateBadgeText · v${device.appVersion} · ID ${device.deviceId.take(10)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = stateColor
                    )
                }

                IconButton(onClick = onRename) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Preimenuj", tint = colors.textSecondary)
                }
                IconButton(onClick = onRevoke) {
                    Icon(Icons.Rounded.Block, contentDescription = "Opozovi", tint = colors.statusError)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (device.micActive) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = if (device.micActive) colors.statusSuccess else colors.textSecondary
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = when {
                            device.micActive -> "Mik: Aktivan"
                            device.micAvailable -> "Mik: Spreman (OFF)"
                            else -> "Mik: Bez dozvole"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (device.cameraActive) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = if (device.cameraActive) colors.statusSuccess else colors.textSecondary
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = when {
                            device.cameraActive -> "Kamera: Aktivna"
                            device.cameraAvailable -> "Kamera: Spremna (OFF)"
                            else -> "Kamera: Bez dozvole"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary
                    )
                }
            }

            Text(
                text = buildString {
                    append("Uloga: ")
                    append(
                        when (device.currentRole) {
                            "CAMERA" -> "Bebina soba"
                            "PARENT_MOBILE" -> "Roditelj"
                            else -> "Pripravnost"
                        }
                    )
                    if (device.lastServerCommAtMillis > 0L) {
                        append(" · Zadnja veza: ${timeFmt.format(Date(device.lastServerCommAtMillis))}")
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary
            )

            if (device.recoveryNeeded || !device.lastError.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.cardSurfaceSoft, RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = colors.statusWarn, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = device.lastError ?: "Potrebno je otvoriti aplikaciju na uređaju.",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.statusWarn
                    )
                }
            }

            Button(
                onClick = onOpen,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.buttonPrimaryBg,
                    contentColor = colors.buttonPrimaryFg
                )
            ) {
                Text("Otvori nadzor uređaja", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
