package com.makibaby.sleep.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.makibaby.sleep.service.DeviceStandbyService
import com.makibaby.sleep.util.DeviceRoleDetector
import com.makibaby.sleep.worker.StandbyRecoveryWorker

class BootRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        if (DeviceRoleDetector.isTvDevice(context)) return
        if (!DeviceStandbyService.isEligibleForStandby(context)) return

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val work = OneTimeWorkRequestBuilder<StandbyRecoveryWorker>()
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "makibaby_standby_boot_recovery",
            ExistingWorkPolicy.REPLACE,
            work
        )
    }
}
