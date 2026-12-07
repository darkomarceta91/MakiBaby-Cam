package com.makibaby.sleep.ui.screens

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.unit.dp
import com.makibaby.sleep.data.local.SleepDatabase
import com.makibaby.sleep.data.local.SleepEventEntity
import com.makibaby.sleep.data.local.SleepSessionEntity
import com.makibaby.sleep.notification.NotificationHelper
import com.makibaby.sleep.ui.theme.MakiTheme
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepHistoryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { SleepDatabase.getInstance(context) }
    val sessionDao = remember { db.sleepSessionDao() }
    val eventDao = remember { db.sleepEventDao() }

    val sessions by sessionDao.observeAll().collectAsState(initial = emptyList())
    val recentEvents by eventDao.observeRecent(150).collectAsState(initial = emptyList())
    val unacknowledged by eventDao.observeUnacknowledged().collectAsState(initial = emptyList())

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Pregled & Sesije, 1 = Događaji
    var selectedSession by remember { mutableStateOf<SleepSessionEntity?>(null) }

    val dateFormat = remember { SimpleDateFormat("dd.MM.yyyy · HH:mm", Locale.getDefault()) }
    val timeOnlyFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val colors = MakiTheme.colors

    val now = System.currentTimeMillis()
    val startOfToday = remember(now / 60000L) {
        Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
    val sevenDaysAgo = startOfToday - (6L * 24L * 3600L * 1000L)

    val todaySessions = remember(sessions, startOfToday) {
        sessions.filter { it.startTimeMillis >= startOfToday }
    }
    val weeklySessions = remember(sessions, sevenDaysAgo) {
        sessions.filter { it.startTimeMillis >= sevenDaysAgo }
    }

    val todayMinutes = remember(todaySessions) {
        todaySessions.sumOf { s ->
            val end = s.endTimeMillis ?: System.currentTimeMillis()
            ((end - s.startTimeMillis) / 60000L).coerceAtLeast(0L)
        }
    }
    val weeklyMinutes = remember(weeklySessions) {
        weeklySessions.sumOf { s ->
            val end = s.endTimeMillis ?: System.currentTimeMillis()
            ((end - s.startTimeMillis) / 60000L).coerceAtLeast(0L)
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
                    title = {
                        Text(
                            if (selectedSession != null) "Detalji sesije" else "Istorija spavanja",
                            color = colors.textPrimary
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            if (selectedSession != null) selectedSession = null else onBack()
                        }) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Nazad",
                                tint = colors.textPrimary
                            )
                        }
                    },
                    actions = {
                        if (selectedSession == null && (sessions.isNotEmpty() || recentEvents.isNotEmpty())) {
                            TextButton(onClick = {
                                scope.launch {
                                    eventDao.clearAll()
                                    sessionDao.clearAll()
                                }
                            }) {
                                Text("Obriši sve", color = colors.accent)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
            }
        ) { padding ->
            val inspectedSession = selectedSession
            if (inspectedSession != null) {
                val sessionEvents by eventDao.observeForSession(inspectedSession.id)
                    .collectAsState(initial = emptyList())
                val durationMin = inspectedSession.endTimeMillis?.let {
                    ((it - inspectedSession.startTimeMillis) / 60000L).coerceAtLeast(1L)
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .navigationBarsPadding()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Card(
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                            border = BorderStroke(1.dp, colors.cardBorder)
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "${inspectedSession.pairedDeviceName} (${if (inspectedSession.role == "CAMERA") "Kamera" else "Roditelj"})",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = "Početak: ${dateFormat.format(Date(inspectedSession.startTimeMillis))}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary
                                )
                                Text(
                                    text = "Trajanje: ${durationMin?.let { formatDuration(it) } ?: "U toku"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.accent,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Zvuk: ${inspectedSession.soundAlertsCount} · Pokret: ${inspectedSession.motionAlertsCount} · Prekidi: ${inspectedSession.connectionInterruptions} · Obnovljeno: ${inspectedSession.connectionRestorations} · Baterija: ${inspectedSession.batteryWarningsCount}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.textPrimary
                                )
                                if (inspectedSession.startBatteryPercent >= 0 || inspectedSession.endBatteryPercent >= 0) {
                                    Text(
                                        text = "Baterija: ${if (inspectedSession.startBatteryPercent >= 0) "${inspectedSession.startBatteryPercent}%" else "?"} → ${if (inspectedSession.endBatteryPercent >= 0) "${inspectedSession.endBatteryPercent}%" else "?"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                        }
                    }

                    item {
                        Text(
                            text = "Hronologija događaja (${sessionEvents.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.textPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (sessionEvents.isEmpty()) {
                        item {
                            Text(
                                text = "Nema zabeleženih pojedinačnih događaja za ovu sesiju.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    } else {
                        items(sessionEvents, key = { it.id }) { event ->
                            EventTimelineCard(
                                event = event,
                                timeText = timeOnlyFormat.format(Date(event.timestampMillis)),
                                onAcknowledge = {
                                    NotificationHelper.acknowledgeAlert(context, event.id, null)
                                }
                            )
                        }
                    }
                }
                return@Scaffold
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (unacknowledged.isNotEmpty()) {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                        border = BorderStroke(1.dp, colors.statusWarn)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.NotificationsActive,
                                contentDescription = null,
                                tint = colors.statusWarn
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Nepotvrđena upozorenja: ${unacknowledged.size}",
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = unacknowledged.first().title,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary
                                )
                            }
                            TextButton(onClick = { NotificationHelper.acknowledgeAll(context) }) {
                                Text("Potvrdi sve", color = colors.accent)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { activeTab = 0 },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (activeTab == 0) colors.buttonPrimaryBg else colors.cardSurface,
                            contentColor = if (activeTab == 0) colors.buttonPrimaryFg else colors.textPrimary
                        )
                    ) {
                        Text("Pregled i sesije", maxLines = 1)
                    }
                    Button(
                        onClick = { activeTab = 1 },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (activeTab == 1) colors.buttonPrimaryBg else colors.cardSurface,
                            contentColor = if (activeTab == 1) colors.buttonPrimaryFg else colors.textPrimary
                        )
                    ) {
                        Text("Događaji (${recentEvents.size})", maxLines = 1)
                    }
                }

                if (activeTab == 0) {
                    if (sessions.isEmpty()) {
                        Card(
                            shape = RoundedCornerShape(24.dp),
                            colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                            border = BorderStroke(1.dp, colors.cardBorder)
                        ) {
                            Column(modifier = Modifier.padding(22.dp)) {
                                Text(
                                    text = "Još nema zabeleženih sesija spavanja.",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.textPrimary
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Svaka sesija, prekid veze i alarm čuvaju se isključivo lokalno na ovom telefonu, bez audio/video snimanja.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textSecondary
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    SummaryStatCard(
                                        title = "Danas",
                                        durationText = formatDuration(todayMinutes),
                                        subtitle = "${todaySessions.size} sesija · Zvuk ${todaySessions.sumOf { it.soundAlertsCount }}",
                                        modifier = Modifier.weight(1f)
                                    )
                                    SummaryStatCard(
                                        title = "Poslednjih 7 dana",
                                        durationText = formatDuration(weeklyMinutes),
                                        subtitle = "${weeklySessions.size} sesija · Prekidi ${weeklySessions.sumOf { it.connectionInterruptions }}",
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            items(sessions, key = { it.id }) { session ->
                                val durationMin = session.endTimeMillis?.let {
                                    ((it - session.startTimeMillis) / 60000L).coerceAtLeast(1L)
                                }
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selectedSession = session },
                                    shape = RoundedCornerShape(20.dp),
                                    colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                                    border = BorderStroke(1.dp, colors.cardBorder)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "${session.pairedDeviceName} · ${if (session.role == "CAMERA") "Kamera" else "Roditelj"}",
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.textPrimary
                                            )
                                            Text(
                                                text = durationMin?.let { formatDuration(it) } ?: "U toku",
                                                color = colors.accent,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Text(
                                            text = "Početak: ${dateFormat.format(Date(session.startTimeMillis))}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary
                                        )
                                        Text(
                                            text = "Zvuk: ${session.soundAlertsCount} · Pokret: ${session.motionAlertsCount} · Prekidi: ${session.connectionInterruptions} · Obnovljeno: ${session.connectionRestorations}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.textPrimary
                                        )
                                        Text(
                                            text = "Dodirnite za detalje i vremensku liniju",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.accent
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    if (recentEvents.isEmpty()) {
                        Card(
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                            border = BorderStroke(1.dp, colors.cardBorder)
                        ) {
                            Text(
                                text = "Još nema zabeleženih događaja.",
                                modifier = Modifier.padding(20.dp),
                                color = colors.textSecondary
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(recentEvents, key = { it.id }) { event ->
                                EventTimelineCard(
                                    event = event,
                                    timeText = dateFormat.format(Date(event.timestampMillis)),
                                    onAcknowledge = {
                                        NotificationHelper.acknowledgeAlert(context, event.id, null)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryStatCard(
    title: String,
    durationText: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    val colors = MakiTheme.colors
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
        border = BorderStroke(1.dp, colors.cardBorder)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
            Text(
                durationText,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
        }
    }
}

@Composable
private fun EventTimelineCard(
    event: SleepEventEntity,
    timeText: String,
    onAcknowledge: () -> Unit
) {
    val colors = MakiTheme.colors
    val accent = when (event.severity) {
        "CRITICAL" -> colors.statusError
        "WARN" -> colors.statusWarn
        else -> colors.statusSuccess
    }
    val icon = when (event.eventType) {
        "BATTERY_LOW" -> Icons.Rounded.BatteryAlert
        "CAMERA_OFFLINE", "CONNECTION_LOST" -> Icons.Rounded.WifiOff
        "CONNECTION_RESTORED" -> Icons.Rounded.CheckCircle
        "SOUND_ALERT", "MOTION_ALERT", "AUDIO_INTERRUPTED", "ACCESS_REQUEST" -> Icons.Rounded.NotificationsActive
        else -> Icons.Rounded.Schedule
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
        border = BorderStroke(1.dp, if (event.requiresAck && !event.acknowledged) accent else colors.cardBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = event.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary
                    )
                }
                if (event.detail.isNotBlank()) {
                    Text(
                        text = event.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                if (event.requiresAck) {
                    if (event.acknowledged) {
                        Text(
                            text = "Potvrđeno",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.statusSuccess,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        OutlinedButton(
                            onClick = onAcknowledge,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, accent),
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Text("Potvrdi (Viđeno)", color = accent)
                        }
                    }
                }
            }
        }
    }
}

private fun formatDuration(totalMinutes: Long): String {
    if (totalMinutes < 60L) return "${totalMinutes} min"
    val h = totalMinutes / 60L
    val m = totalMinutes % 60L
    return "${h}h ${m}m"
}
