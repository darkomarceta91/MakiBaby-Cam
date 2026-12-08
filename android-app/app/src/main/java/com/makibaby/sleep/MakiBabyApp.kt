package com.makibaby.sleep

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class MakiBabyApp : Application() {

    companion object {
        const val CHANNEL_CAMERA_SERVICE = "makibaby_camera_service"
        const val CHANNEL_PARENT_SERVICE = "makibaby_parent_service"
        const val CHANNEL_STANDBY_SERVICE = "makibaby_standby_service"
        const val CHANNEL_RECOVERY = "makibaby_recovery"
        const val CHANNEL_ALERTS = "makibaby_alerts"
        const val CHANNEL_ALERTS_SOUND_ONLY = "makibaby_alerts_sound_only"
        const val CHANNEL_ALERTS_VIBRATE_ONLY = "makibaby_alerts_vibrate_only"
        const val CHANNEL_ALERTS_SILENT = "makibaby_alerts_silent"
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

            val parentChannel = NotificationChannel(
                CHANNEL_PARENT_SERVICE,
                getString(R.string.notif_channel_parent_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_parent_desc)
                setShowBadge(false)
            }

            val standbyChannel = NotificationChannel(
                CHANNEL_STANDBY_SERVICE,
                getString(R.string.notif_channel_standby_name),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = getString(R.string.notif_channel_standby_desc)
                setShowBadge(false)
            }

            val recoveryChannel = NotificationChannel(
                CHANNEL_RECOVERY,
                getString(R.string.notif_channel_recovery_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notif_channel_recovery_desc)
            }

            val alertsSoundVibrate = NotificationChannel(
                CHANNEL_ALERTS,
                getString(R.string.notif_channel_alerts_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notif_channel_alerts_desc)
                enableVibration(true)
            }

            val alertsSoundOnly = NotificationChannel(
                CHANNEL_ALERTS_SOUND_ONLY,
                getString(R.string.notif_channel_alerts_sound_only_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notif_channel_alerts_desc)
                enableVibration(false)
            }

            val alertsVibrateOnly = NotificationChannel(
                CHANNEL_ALERTS_VIBRATE_ONLY,
                getString(R.string.notif_channel_alerts_vibrate_only_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notif_channel_alerts_desc)
                setSound(null, null)
                enableVibration(true)
            }

            val alertsSilent = NotificationChannel(
                CHANNEL_ALERTS_SILENT,
                getString(R.string.notif_channel_alerts_silent_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.notif_channel_alerts_desc)
                setSound(null, null)
                enableVibration(false)
            }

            manager.createNotificationChannel(cameraChannel)
            manager.createNotificationChannel(parentChannel)
            manager.createNotificationChannel(standbyChannel)
            manager.createNotificationChannel(recoveryChannel)
            manager.createNotificationChannel(alertsSoundVibrate)
            manager.createNotificationChannel(alertsSoundOnly)
            manager.createNotificationChannel(alertsVibrateOnly)
            manager.createNotificationChannel(alertsSilent)
        }
    }
}
