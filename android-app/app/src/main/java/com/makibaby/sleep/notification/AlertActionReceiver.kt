package com.makibaby.sleep.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlertActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_ACKNOWLEDGE_ALERT = "com.makibaby.sleep.ACTION_ACKNOWLEDGE_ALERT"
        const val EXTRA_EVENT_ID = "extra_event_id"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_ACKNOWLEDGE_ALERT) {
            val eventId = intent.getLongExtra(EXTRA_EVENT_ID, 0L)
            val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
            NotificationHelper.acknowledgeAlert(
                context = context,
                eventId = eventId,
                notificationId = notificationId.takeIf { it >= 0 }
            )
        }
    }
}
