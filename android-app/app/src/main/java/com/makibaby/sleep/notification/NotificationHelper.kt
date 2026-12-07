package com.makibaby.sleep.notification

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.makibaby.sleep.MainActivity
import com.makibaby.sleep.MakiBabyApp
import com.makibaby.sleep.R
import com.makibaby.sleep.data.local.MonitorSettings
import com.makibaby.sleep.data.local.SleepDatabase
import com.makibaby.sleep.data.local.SleepEventEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class PendingCriticalAlert(
    val eventId: Long,
    val notificationId: Int,
    val eventType: String,
    val title: String,
    val body: String,
    val createdAtMillis: Long
)

object NotificationHelper {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastAlertByKey = ConcurrentHashMap<String, Long>()
    private var repeatJob: Job? = null

    private val _unacknowledgedAlerts = MutableStateFlow<List<PendingCriticalAlert>>(emptyList())
    val unacknowledgedAlerts = _unacknowledgedAlerts.asStateFlow()

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isDoNotDisturbActive(context: Context): Boolean {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val filter = manager.currentInterruptionFilter
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    fun postSmartAlert(
        context: Context,
        settings: MonitorSettings,
        sessionId: Long?,
        roomId: String,
        roomName: String,
        eventType: String,
        title: String,
        body: String,
        severity: String = "WARN", // INFO | WARN | CRITICAL
        requiresAck: Boolean = false,
        cooldownKey: String = eventType,
        cooldownMs: Long = (settings.alertCooldownSeconds * 1000L).coerceAtLeast(5000L),
        onLogged: ((Long) -> Unit)? = null
    ) {
        val now = System.currentTimeMillis()
        val prev = lastAlertByKey[cooldownKey] ?: 0L
        if (now - prev < cooldownMs) return
        lastAlertByKey[cooldownKey] = now

        scope.launch {
            val db = SleepDatabase.getInstance(context)
            val eventId = if (sessionId != null && sessionId > 0L) {
                db.sleepEventDao().insert(
                    SleepEventEntity(
                        sessionId = sessionId,
                        roomId = roomId,
                        roomName = roomName,
                        timestampMillis = now,
                        eventType = eventType,
                        title = title,
                        detail = body,
                        severity = severity,
                        requiresAck = requiresAck,
                        acknowledged = false
                    )
                )
            } else {
                0L
            }
            onLogged?.invoke(eventId)

            val notificationId = ((eventType.hashCode() and 0x0FFF) + 2000)
            if (requiresAck) {
                val alert = PendingCriticalAlert(
                    eventId = eventId,
                    notificationId = notificationId,
                    eventType = eventType,
                    title = title,
                    body = body,
                    createdAtMillis = now
                )
                _unacknowledgedAlerts.value =
                    _unacknowledgedAlerts.value.filterNot { it.eventType == eventType } + alert
                ensureRepeatLoop(context.applicationContext)
            }

            dispatchSystemNotification(
                context = context,
                settings = settings,
                notificationId = notificationId,
                eventId = eventId,
                eventType = eventType,
                title = title,
                body = body,
                severity = severity,
                requiresAck = requiresAck
            )
        }
    }

    fun acknowledgeAlert(context: Context, eventId: Long, notificationId: Int? = null) {
        val now = System.currentTimeMillis()
        val current = _unacknowledgedAlerts.value
        val matched = current.filter { (eventId > 0L && it.eventId == eventId) || (notificationId != null && it.notificationId == notificationId) }
        _unacknowledgedAlerts.value = current.filterNot {
            (eventId > 0L && it.eventId == eventId) || (notificationId != null && it.notificationId == notificationId)
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        matched.forEach { manager.cancel(it.notificationId) }
        if (notificationId != null) manager.cancel(notificationId)

        if (_unacknowledgedAlerts.value.isEmpty()) {
            repeatJob?.cancel()
            repeatJob = null
        }

        if (eventId > 0L) {
            scope.launch {
                val db = SleepDatabase.getInstance(context)
                db.acknowledgeEventAndUpdateSession(eventId, now)
            }
        }
    }

    fun acknowledgeAll(context: Context) {
        val now = System.currentTimeMillis()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        _unacknowledgedAlerts.value.forEach { manager.cancel(it.notificationId) }
        _unacknowledgedAlerts.value = emptyList()
        repeatJob?.cancel()
        repeatJob = null
        scope.launch {
            SleepDatabase.getInstance(context).acknowledgeAllAndUpdateSessions(now)
        }
    }

    fun clearSessionCooldowns() {
        lastAlertByKey.clear()
    }

    private fun ensureRepeatLoop(appContext: Context) {
        if (repeatJob?.isActive == true) return
        repeatJob = scope.launch {
            while (isActive) {
                val pending = _unacknowledgedAlerts.value
                if (pending.isEmpty()) break
                val settings = com.makibaby.sleep.data.local.SecureDeviceStore(appContext).getSettings()
                if (!settings.repeatUnacknowledgedAlerts) break
                val intervalMs = (settings.repeatAlertIntervalSeconds * 1000L).coerceIn(20_000L, 180_000L)
                delay(intervalMs)
                val stillPending = _unacknowledgedAlerts.value
                if (stillPending.isEmpty()) break
                val latest = stillPending.last()
                // Najviše 3 ponavljanja za isti nepotvrđeni alarm (bez beskonačnog spama)
                if (System.currentTimeMillis() - latest.createdAtMillis <= intervalMs * 4L) {
                    dispatchSystemNotification(
                        context = appContext,
                        settings = settings,
                        notificationId = latest.notificationId,
                        eventId = latest.eventId,
                        eventType = latest.eventType,
                        title = "Podsetnik: ${latest.title}",
                        body = latest.body,
                        severity = "CRITICAL",
                        requiresAck = true
                    )
                } else {
                    break
                }
            }
        }
    }

    private fun dispatchSystemNotification(
        context: Context,
        settings: MonitorSettings,
        notificationId: Int,
        eventId: Long,
        eventType: String,
        title: String,
        body: String,
        severity: String,
        requiresAck: Boolean
    ) {
        if (!hasNotificationPermission(context)) return

        val channelId = when {
            isDoNotDisturbActive(context) -> MakiBabyApp.CHANNEL_ALERTS_SILENT
            settings.alertSoundEnabled && settings.alertVibrationEnabled -> MakiBabyApp.CHANNEL_ALERTS
            settings.alertSoundEnabled && !settings.alertVibrationEnabled -> MakiBabyApp.CHANNEL_ALERTS_SOUND_ONLY
            !settings.alertSoundEnabled && settings.alertVibrationEnabled -> MakiBabyApp.CHANNEL_ALERTS_VIBRATE_ONLY
            else -> MakiBabyApp.CHANNEL_ALERTS_SILENT
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openPending)
            .setAutoCancel(!requiresAck)
            .setPriority(
                if (severity == "CRITICAL") NotificationCompat.PRIORITY_HIGH
                else NotificationCompat.PRIORITY_DEFAULT
            )

        if (requiresAck) {
            val ackIntent = Intent(context, AlertActionReceiver::class.java).apply {
                action = AlertActionReceiver.ACTION_ACKNOWLEDGE_ALERT
                putExtra(AlertActionReceiver.EXTRA_EVENT_ID, eventId)
                putExtra(AlertActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
            }
            val ackPending = PendingIntent.getBroadcast(
                context,
                notificationId + 500,
                ackIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Potvrdi (Viđeno)", ackPending)
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(notificationId, builder.build())
    }
}
