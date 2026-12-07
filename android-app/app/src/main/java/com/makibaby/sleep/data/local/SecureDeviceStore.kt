package com.makibaby.sleep.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.makibaby.sleep.BuildConfig
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.util.DeviceRoleDetector
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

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
    val onboardingCompleted: Boolean = false
) {
    fun effectiveSignalingUrl(): String {
        val override = signalingUrl.trim()
        if (override.isNotBlank()) return normalizeToSignalingWsUrl(override)
        val def = BuildConfig.DEFAULT_BACKEND_URL.trim()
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

class SecureDeviceStore(private val context: Context) {

    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "makibaby_secure_prefs",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun isLocalAdminPinConfigured(): Boolean {
        val salt = prefs.getString("local_admin_pin_salt", null)
        val hash = prefs.getString("local_admin_pin_hash", null)
        return !salt.isNullOrBlank() && !hash.isNullOrBlank()
    }

    fun claimLocalAdminPin(pin: String): Boolean {
        val trimmed = pin.trim()
        if (trimmed.length < 4 || trimmed.length > 32) return false
        if (isLocalAdminPinConfigured()) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = pbkdf2(trimmed, salt)
        prefs.edit()
            .putString("local_admin_pin_salt", salt.toHex())
            .putString("local_admin_pin_hash", hash.toHex())
            .apply()
        return true
    }

    fun verifyLocalAdminPin(pin: String): Boolean {
        val trimmed = pin.trim()
        val saltHex = prefs.getString("local_admin_pin_salt", null) ?: return false
        val hashHex = prefs.getString("local_admin_pin_hash", null) ?: return false
        val salt = saltHex.fromHex() ?: return false
        val expected = hashHex.fromHex() ?: return false
        val actual = pbkdf2(trimmed, salt)
        return MessageDigest.isEqual(actual, expected)
    }

    private fun pbkdf2(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 65_536, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return factory.generateSecret(spec).encoded
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.fromHex(): ByteArray? {
        if (length % 2 != 0) return null
        return runCatching {
            chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }.getOrNull()
    }

    fun getOrCreatePeerId(): String {
        val existing = prefs.getString("local_peer_id", null)
        if (existing != null) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString("local_peer_id", created).apply()
        return created
    }

    fun getOrCreateDeviceId(): String {
        val existing = prefs.getString("device_unique_id", null)
        if (existing != null) return existing
        val created = "and-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        prefs.edit().putString("device_unique_id", created).apply()
        return created
    }

    fun getOrCreateDeviceSecret(): String {
        val existing = prefs.getString("device_secret_hex", null)
        if (existing != null) return existing
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val hex = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString("device_secret_hex", hex).apply()
        return hex
    }

    fun getRegisteredRole(): DeviceRole? {
        if (DeviceRoleDetector.isTvDevice(context)) return DeviceRole.PARENT_TV
        val saved = DeviceRole.fromWire(prefs.getString("registered_device_role", null))
        return if (saved == DeviceRole.PARENT_TV) null else saved
    }

    fun saveRegisteredRole(role: DeviceRole): DeviceRole {
        val finalRole = if (DeviceRoleDetector.isTvDevice(context)) {
            DeviceRole.PARENT_TV
        } else if (role == DeviceRole.PARENT_TV) {
            DeviceRole.PARENT_MOBILE
        } else {
            role
        }
        prefs.edit().putString("registered_device_role", finalRole.wireValue).apply()
        return finalRole
    }

    fun clearRegisteredRole() {
        if (DeviceRoleDetector.isTvDevice(context)) return
        prefs.edit().remove("registered_device_role").apply()
    }

    fun getExistingCameraRoomOrNull(): CameraRoomIdentity? {
        val roomId = prefs.getString("camera_room_id", null)?.takeIf { it.isNotBlank() } ?: return null
        val roomName = (prefs.getString("camera_room_name", null)
            ?: prefs.getString("camera_room_code", null))?.takeIf { it.isNotBlank() } ?: return null
        return CameraRoomIdentity(roomId = roomId, roomName = roomName)
    }

    fun getOrCreateCameraRoom(): CameraRoomIdentity {
        val roomId = prefs.getString("camera_room_id", null)?.takeIf { it.isNotBlank() }
        val roomName = (prefs.getString("camera_room_name", null)
            ?: prefs.getString("camera_room_code", null))?.takeIf { it.isNotBlank() }
        if (roomId != null && roomName != null) {
            return CameraRoomIdentity(roomId = roomId, roomName = roomName)
        }
        if (roomName != null) {
            val newId = UUID.randomUUID().toString()
            prefs.edit()
                .putString("camera_room_id", newId)
                .putString("camera_room_name", roomName)
                .apply()
            return CameraRoomIdentity(roomId = newId, roomName = roomName)
        }
        return rotateCameraRoom()
    }

    fun renameCameraRoom(newName: String): CameraRoomIdentity {
        val sanitized = newName.trim().replace("\\s+".toRegex(), " ").take(48)
        val current = getOrCreateCameraRoom()
        if (sanitized.length < 3) return current
        prefs.edit()
            .putString("camera_room_id", current.roomId)
            .putString("camera_room_name", sanitized)
            .apply()
        return current.copy(roomName = sanitized)
    }

    fun rotateCameraRoom(): CameraRoomIdentity {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        val suffix = (1..6).map { chars[random.nextInt(chars.length)] }.joinToString("")
        val roomId = UUID.randomUUID().toString()
        val roomName = "SOBA-$suffix"
        prefs.edit()
            .putString("camera_room_id", roomId)
            .putString("camera_room_name", roomName)
            .apply()
        return CameraRoomIdentity(roomId = roomId, roomName = roomName)
    }

    fun getPairedDevices(): List<PairedDevice> {
        val raw = prefs.getString("paired_devices_json", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val list = mutableListOf<PairedDevice>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val roomName = obj.optString("roomName", "").ifBlank { obj.optString("roomCode", "") }
            if (roomName.isBlank()) continue
            list.add(
                PairedDevice(
                    roomId = obj.optString("roomId", ""),
                    roomName = roomName,
                    deviceName = obj.optString("deviceName", roomName),
                    role = obj.optString("role", "CAMERA"),
                    pairedAtMillis = obj.optLong("pairedAtMillis", System.currentTimeMillis())
                )
            )
        }
        return list
    }

    fun savePairedDevice(device: PairedDevice) {
        val current = getPairedDevices().filterNot {
            (device.roomId.isNotBlank() && it.roomId == device.roomId) ||
                it.roomName.equals(device.roomName, ignoreCase = true)
        }.toMutableList()
        current.add(0, device)
        writePairedDevices(current)
        prefs.edit()
            .putString("last_active_room", device.roomName)
            .putString("last_active_room_id", device.roomId)
            .apply()
    }

    fun setLastActiveRoom(roomId: String, roomName: String) {
        prefs.edit()
            .putString("last_active_room", roomName)
            .putString("last_active_room_id", roomId)
            .apply()
    }

    fun updatePairedRoomName(roomId: String, newRoomName: String) {
        val current = getPairedDevices().map { d ->
            if ((roomId.isNotBlank() && d.roomId == roomId)) {
                d.copy(roomName = newRoomName, deviceName = newRoomName)
            } else {
                d
            }
        }
        writePairedDevices(current)
        prefs.edit()
            .putString("last_active_room", newRoomName)
            .putString("last_active_room_id", roomId)
            .apply()
    }

    fun removePairedDevice(roomNameOrId: String) {
        val updated = getPairedDevices().filterNot {
            it.roomName.equals(roomNameOrId, ignoreCase = true) ||
                (it.roomId.isNotBlank() && it.roomId == roomNameOrId)
        }
        writePairedDevices(updated)
    }

    private fun writePairedDevices(list: List<PairedDevice>) {
        val arr = JSONArray()
        list.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("roomId", d.roomId)
                    put("roomName", d.roomName)
                    put("deviceName", d.deviceName)
                    put("role", d.role)
                    put("pairedAtMillis", d.pairedAtMillis)
                }
            )
        }
        prefs.edit().putString("paired_devices_json", arr.toString()).apply()
    }

    fun getLastActiveRoomName(): String? = prefs.getString("last_active_room", null)
    fun getLastActiveRoomId(): String? = prefs.getString("last_active_room_id", null)

    fun saveSettings(settings: MonitorSettings) {
        prefs.edit()
            .putString("signaling_url", settings.signalingUrl.trim())
            .putString("stun_url", settings.stunUrl.trim())
            .putString("turn_url", settings.turnUrl.trim())
            .putString("turn_username", settings.turnUsername.trim())
            .putString("turn_password", settings.turnPassword)
            .putInt("sound_sensitivity", settings.soundSensitivity)
            .putInt("motion_sensitivity", settings.motionSensitivity)
            .putInt("alert_cooldown", settings.alertCooldownSeconds)
            .putBoolean("sound_alerts_enabled", settings.soundAlertsEnabled)
            .putBoolean("motion_alerts_enabled", settings.motionAlertsEnabled)
            .putBoolean("local_cry_detection", settings.localCryDetectionEnabled)
            .putBoolean("auto_dim_camera", settings.autoDimCameraScreen)
            .putString("default_quality", settings.defaultQuality)
            .putString("camera_preset", settings.cameraPreset)
            .putInt("low_battery_threshold", settings.lowBatteryThreshold.coerceIn(10, 40))
            .putBoolean("alert_camera_disconnected", settings.alertCameraDisconnected)
            .putBoolean("alert_connection_restored", settings.alertConnectionRestored)
            .putBoolean("alert_low_battery", settings.alertLowBattery)
            .putBoolean("alert_viewer_left", settings.alertViewerLeft)
            .putBoolean("alert_access_requests", settings.alertAccessRequests)
            .putBoolean("alert_viewer_connected", settings.alertViewerConnected)
            .putBoolean("alert_audio_interrupted", settings.alertAudioInterrupted)
            .putBoolean("alert_sound_enabled", settings.alertSoundEnabled)
            .putBoolean("alert_vibration_enabled", settings.alertVibrationEnabled)
            .putBoolean("repeat_unacknowledged_alerts", settings.repeatUnacknowledgedAlerts)
            .putInt("repeat_alert_interval", settings.repeatAlertIntervalSeconds.coerceIn(20, 180))
            .putBoolean("onboarding_completed", settings.onboardingCompleted)
            .apply()
    }

    fun getSettings(): MonitorSettings {
        return MonitorSettings(
            signalingUrl = prefs.getString("signaling_url", "") ?: "",
            stunUrl = prefs.getString("stun_url", "stun:stun.l.google.com:19302") ?: "stun:stun.l.google.com:19302",
            turnUrl = prefs.getString("turn_url", "") ?: "",
            turnUsername = prefs.getString("turn_username", "") ?: "",
            turnPassword = prefs.getString("turn_password", "") ?: "",
            soundSensitivity = prefs.getInt("sound_sensitivity", 55),
            motionSensitivity = prefs.getInt("motion_sensitivity", 50),
            alertCooldownSeconds = prefs.getInt("alert_cooldown", 20),
            soundAlertsEnabled = prefs.getBoolean("sound_alerts_enabled", true),
            motionAlertsEnabled = prefs.getBoolean("motion_alerts_enabled", true),
            localCryDetectionEnabled = prefs.getBoolean("local_cry_detection", true),
            autoDimCameraScreen = prefs.getBoolean("auto_dim_camera", true),
            defaultQuality = prefs.getString("default_quality", "AUTO") ?: "AUTO",
            cameraPreset = prefs.getString("camera_preset", CameraPowerPreset.NORMAL.name) ?: CameraPowerPreset.NORMAL.name,
            lowBatteryThreshold = prefs.getInt("low_battery_threshold", 20),
            alertCameraDisconnected = prefs.getBoolean("alert_camera_disconnected", true),
            alertConnectionRestored = prefs.getBoolean("alert_connection_restored", true),
            alertLowBattery = prefs.getBoolean("alert_low_battery", true),
            alertViewerLeft = prefs.getBoolean("alert_viewer_left", true),
            alertAccessRequests = prefs.getBoolean("alert_access_requests", true),
            alertViewerConnected = prefs.getBoolean("alert_viewer_connected", true),
            alertAudioInterrupted = prefs.getBoolean("alert_audio_interrupted", true),
            alertSoundEnabled = prefs.getBoolean("alert_sound_enabled", true),
            alertVibrationEnabled = prefs.getBoolean("alert_vibration_enabled", true),
            repeatUnacknowledgedAlerts = prefs.getBoolean("repeat_unacknowledged_alerts", true),
            repeatAlertIntervalSeconds = prefs.getInt("repeat_alert_interval", 45),
            onboardingCompleted = prefs.getBoolean("onboarding_completed", false)
        )
    }

    fun exportAdminConfigJson(): String {
        val s = getSettings()
        return JSONObject().apply {
            put("signalingUrl", s.signalingUrl)
            put("stunUrl", s.stunUrl)
            put("turnUrl", s.turnUrl)
            put("defaultQuality", s.defaultQuality)
            put("soundSensitivity", s.soundSensitivity)
            put("motionSensitivity", s.motionSensitivity)
            put("alertCooldownSeconds", s.alertCooldownSeconds)
        }.toString(2)
    }

    fun importAdminConfigJson(raw: String): Result<MonitorSettings> {
        return runCatching {
            val obj = JSONObject(raw)
            val current = getSettings()
            val updated = current.copy(
                signalingUrl = obj.optString("signalingUrl", current.signalingUrl),
                stunUrl = obj.optString("stunUrl", current.stunUrl),
                turnUrl = obj.optString("turnUrl", current.turnUrl),
                turnUsername = obj.optString("turnUsername", current.turnUsername),
                turnPassword = obj.optString("turnPassword", current.turnPassword),
                defaultQuality = obj.optString("defaultQuality", current.defaultQuality),
                soundSensitivity = obj.optInt("soundSensitivity", current.soundSensitivity),
                motionSensitivity = obj.optInt("motionSensitivity", current.motionSensitivity),
                alertCooldownSeconds = obj.optInt("alertCooldownSeconds", current.alertCooldownSeconds)
            )
            saveSettings(updated)
            updated
        }
    }
}
