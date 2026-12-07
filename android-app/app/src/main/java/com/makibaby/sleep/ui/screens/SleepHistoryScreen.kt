package com.makibaby.sleep.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.makibaby.sleep.data.local.SleepDatabase
import com.makibaby.sleep.ui.theme.CreamCanvas
import com.makibaby.sleep.ui.theme.MidnightBlue
import com.makibaby.sleep.ui.theme.MutedSlate
import com.makibaby.sleep.ui.theme.PureWhite
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepHistoryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { SleepDatabase.getInstance(context).sleepSessionDao() }
    val sessions by dao.observeAll().collectAsState(initial = emptyList())
    val dateFormat = remember { SimpleDateFormat("dd.MM.yyyy · HH:mm", Locale.getDefault()) }

    Scaffold(
        containerColor = CreamCanvas,
        topBar = {
            TopAppBar(
                title = { Text("Istorija spavanja") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Nazad")
                    }
                },
                actions = {
                    if (sessions.isNotEmpty()) {
                        TextButton(onClick = { scope.launch { dao.clearAll() } }) {
                            Text("Obriši sve")
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (sessions.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "Još nema zabeleženih sesija spavanja.",
                    style = MaterialTheme.typography.titleMedium,
                    color = MidnightBlue
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Svaka sesija praćenja se lokalno čuva samo na vašem telefonu.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MutedSlate
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(sessions, key = { it.id }) { session ->
                    val durationMin = session.endTimeMillis?.let {
                        ((it - session.startTimeMillis) / 60000L).coerceAtLeast(1)
                    }
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = PureWhite)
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
                                    text = session.pairedDeviceName,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MidnightBlue
                                )
                                Text(
                                    text = durationMin?.let { "$it min" } ?: "U toku",
                                    color = MutedSlate,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                            Text(
                                text = "Početak: ${dateFormat.format(Date(session.startTimeMillis))}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MutedSlate
                            )
                            Text(
                                text = "Zvuk: ${session.soundAlertsCount} · Pokret: ${session.motionAlertsCount} · Prekidi: ${session.connectionInterruptions}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MidnightBlue
                            )
                        }
                    }
                }
            }
        }
    }
}
