package com.makibaby.sleep.worker

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.makibaby.sleep.BuildConfig
import com.makibaby.sleep.data.local.CentralConsentChoice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.service.DeviceStandbyService
import com.makibaby.sleep.util.DeviceRoleDetector

class StandbyRecoveryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (DeviceRoleDetector.isTvDevice(applicationContext)) return Result.success()
        val store = SecureDeviceStore(applicationContext)
        val settings = store.getSettings()
        val consent = store.getCentralConsentChoice()
        if (!settings.standbyEnabled || consent != CentralConsentChoice.GRANTED) {
            return Result.success()
        }

        val micAvail = ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val camAvail = ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val baseUrl = settings.resolveBackendBaseUrl()
        val deviceId = store.getOrCreateDeviceId()
        val deviceSecret = store.getOrCreateDeviceSecret()
        val currentRole = store.getRegisteredRole()?.wireValue ?: "UNSELECTED"

        if (!store.isCentralRegistrationSynced() && baseUrl.isNotBlank()) {
            val regRes = BackendConfigClient.registerCentralDevice(
                baseUrl = baseUrl,
                deviceId = deviceId,
                deviceSecret = deviceSecret,
                deviceName = Build.MODEL ?: "MakiBaby telefon",
                appVersion = BuildConfig.VERSION_NAME,
                currentRole = currentRole,
                consentStatus = consent,
                micAvailable = micAvail,
                cameraAvailable = camAvail
            )
            regRes.onSuccess {
                store.setCentralRegistrationSynced(true)
                store.saveCentralConsentChoice(it.consentStatus, it.registeredAtMillis)
            }
        }

        val startedStandby = DeviceStandbyService.ensureRunningIfEligible(applicationContext)
        val recoveryNeeded = !startedStandby
        store.setStandbyRecoveryNeeded(recoveryNeeded)

        if (recoveryNeeded) {
            DeviceStandbyService.postRecoveryPromptNotification(
                applicationContext,
                "Uređaj je ponovo pokrenut. Dodirnite da vratite MakiBaby Sleep u pripravnost."
            )
        }

        if (baseUrl.isNotBlank()) {
            BackendConfigClient.updateCentralStatus(
                baseUrl = baseUrl,
                deviceId = deviceId,
                deviceSecret = deviceSecret,
                appVersion = BuildConfig.VERSION_NAME,
                currentRole = currentRole,
                micAvailable = micAvail,
                cameraAvailable = camAvail,
                standbyState = if (startedStandby) "STANDBY" else "OFFLINE",
                micActive = false,
                cameraActive = false,
                recoveryNeeded = recoveryNeeded,
                lastError = if (recoveryNeeded) "Potrebno otvaranje aplikacije nakon restarta." else null
            )
        }

        return Result.success()
    }
}
