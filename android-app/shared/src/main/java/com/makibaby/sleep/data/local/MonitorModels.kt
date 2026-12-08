package com.makibaby.sleep.data.local

data class CameraRoomIdentity(
    val roomId: String,
    val roomName: String
)

data class PairedDevice(
    val roomId: String,
    val roomName: String,
    val deviceName: String,
    val role: String,
    val pairedAtMillis: Long
)

data class RoomViewerDevice(
    val deviceId: String,
    val deviceName: String,
    val deviceType: String,
    val role: String,
    val online: Boolean,
    val watching: Boolean,
    val connectedAtMillis: Long?,
    val lastSeenMillis: Long
)

data class PendingAccessRequest(
    val deviceId: String,
    val deviceName: String,
    val deviceType: String,
    val role: String,
    val requestedAtMillis: Long
)

data class BlockedRoomDevice(
    val deviceId: String,
    val deviceName: String,
    val deviceType: String,
    val role: String,
    val blockedAtMillis: Long
)

enum class CentralConsentChoice(val wireValue: String) {
    PENDING("pending"),
    GRANTED("granted"),
    DECLINED("declined"),
    REVOKED("revoked");

    companion object {
        fun fromWire(raw: String?): CentralConsentChoice = when (raw?.trim()?.lowercase()) {
            "granted" -> GRANTED
            "declined" -> DECLINED
            "revoked" -> REVOKED
            else -> PENDING
        }
    }
}

enum class CameraPowerPreset(val labelSr: String, val descSr: String) {
    NORMAL("Normalan rad", "Puni kvalitet slike i standardno osvežavanje"),
    BATTERY_SAVER("Štednja baterije", "Niža rezolucija i FPS, prigušen ekran, aktivan zvuk"),
    WEAK_INTERNET("Slaba internet veza", "Smanjen protok videa, prioritet na stabilnom zvuku")
}

data class MonitorSettings(
    val signalingUrl: String = "",
    val stunUrl: String = "stun:stun.l.google.com:19302",
    val turnUrl: String = "",
    val turnUsername: String = "",
    val turnPassword: String = "",
    val soundSensitivity: Int = 55,
    val motionSensitivity: Int = 50,
    val alertCooldownSeconds: Int = 20,
    val soundAlertsEnabled: Boolean = true,
    val motionAlertsEnabled: Boolean = true,
    val localCryDetectionEnabled: Boolean = true,
    val autoDimCameraScreen: Boolean = true,
    val defaultQuality: String = "AUTO",
    val cameraPreset: String = CameraPowerPreset.NORMAL.name,
    val lowBatteryThreshold: Int = 20,
    val alertCameraDisconnected: Boolean = true,
    val alertConnectionRestored: Boolean = true,
    val alertLowBattery: Boolean = true,
    val alertViewerLeft: Boolean = true,
    val alertAccessRequests: Boolean = true,
    val alertViewerConnected: Boolean = true,
    val alertAudioInterrupted: Boolean = true,
    val alertSoundEnabled: Boolean = true,
    val alertVibrationEnabled: Boolean = true,
    val repeatUnacknowledgedAlerts: Boolean = true,
    val repeatAlertIntervalSeconds: Int = 45,
    val onboardingCompleted: Boolean = false,
    val standbyEnabled: Boolean = true,
    val defaultBackendUrl: String = "https://makibaby-sleep-signaling.onrender.com"
) {
    fun effectiveSignalingUrl(): String {
        val override = signalingUrl.trim()
        if (override.isNotBlank()) return normalizeToSignalingWsUrl(override)
        val def = defaultBackendUrl.trim()
        if (def.isBlank()) return ""
        return normalizeToSignalingWsUrl(def)
    }

    private fun normalizeToSignalingWsUrl(raw: String): String {
        val clean = raw.trim().trimEnd('/')
        if (clean.isBlank()) return ""
        val withWsScheme = when {
            clean.startsWith("wss://", ignoreCase = true) -> "wss://${clean.substring(6)}"
            clean.startsWith("ws://", ignoreCase = true) -> "ws://${clean.substring(5)}"
            clean.startsWith("https://", ignoreCase = true) -> "wss://${clean.substring(8)}"
            clean.startsWith("http://", ignoreCase = true) -> "ws://${clean.substring(7)}"
            else -> "wss://$clean"
        }
        return if (withWsScheme.endsWith("/ws")) withWsScheme else "$withWsScheme/ws"
    }

    fun resolveBackendBaseUrl(): String {
        val raw = effectiveSignalingUrl()
        if (raw.isBlank()) return ""
        return raw
            .replaceFirst("^wss://".toRegex(), "https://")
            .replaceFirst("^ws://".toRegex(), "http://")
            .replaceFirst("/ws$".toRegex(), "")
            .trimEnd('/')
    }

    fun hasValidSignalingUrl(): Boolean = effectiveSignalingUrl().isNotBlank()

    fun hasTurnCredentials(): Boolean {
        return turnUrl.trim().isNotBlank() &&
            turnUsername.trim().isNotBlank() &&
            turnPassword.trim().isNotBlank()
    }

    fun resolveCameraPreset(): CameraPowerPreset {
        return runCatching { CameraPowerPreset.valueOf(cameraPreset) }
            .getOrDefault(CameraPowerPreset.NORMAL)
    }
}
