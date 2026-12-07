package com.makibaby.sleep

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class MakiBabyApp : Application() {

    companion object {
        const val CHANNEL_CAMERA_SERVICE = "makibaby_camera_service"
        const val CHANNEL_ALERTS = "makibaby_alerts"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)

            val cameraChannel = NotificationChannel(
                CHANNEL_CAMERA_SERVICE,
                getString(R.string.notif_channel_camera_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_camera_desc)
                setShowBadge(false)
            }

            val alertsChannel = NotificationChannel(
                CHANNEL_ALERTS,
                getString(R.string.notif_channel_alerts_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notif_channel_alerts_desc)
                enableVibration(true)
            }

            manager.createNotificationChannel(cameraChannel)
            manager.createNotificationChannel(alertsChannel)
        }
    }
}
