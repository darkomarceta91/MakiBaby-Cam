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

data class PairedDevice(
    val roomCode: String,
    val authToken: String,
    val deviceName: String,
    val role: String,
    val pairedAtMillis: Long
)

data class TrustedRoomDevice(
    val deviceId: String,
    val deviceName: String,
    val role: String,
    val online: Boolean,
    val revoked: Boolean
)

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
    val defaultQuality: String = "AUTO"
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
        return DeviceRole.fromWire(prefs.getString("registered_device_role", null))
    }

    fun saveRegisteredRole(role: DeviceRole): DeviceRole {
        val finalRole = if (DeviceRoleDetector.isTvDevice(context) || getRegisteredRole() == DeviceRole.PARENT_TV) {
            DeviceRole.PARENT_TV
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

    fun getOrCreateCameraCredentials(): Pair<String, String> {
        val code = prefs.getString("camera_room_code", null)
        val token = prefs.getString("camera_auth_token", null)
        if (code != null && token != null) return code to token
        return rotateCameraCredentials()
    }

    fun rotateCameraCredentials(): Pair<String, String> {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        val codeSuffix = (1..6).map { chars[random.nextInt(chars.length)] }.joinToString("")
        val roomCode = "MAKI-$codeSuffix"
        val tokenBytes = ByteArray(24)
        random.nextBytes(tokenBytes)
        val authToken = tokenBytes.joinToString("") { "%02x".format(it) }
        prefs.edit()
            .putString("camera_room_code", roomCode)
            .putString("camera_auth_token", authToken)
            .apply()
        return roomCode to authToken
    }

    fun getPairedDevices(): List<PairedDevice> {
        val raw = prefs.getString("paired_devices_json", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val list = mutableListOf<PairedDevice>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            list.add(
                PairedDevice(
                    roomCode = obj.getString("roomCode"),
                    authToken = obj.getString("authToken"),
                    deviceName = obj.optString("deviceName", "Bebi kamera"),
                    role = obj.optString("role", "CAMERA"),
                    pairedAtMillis = obj.optLong("pairedAtMillis", System.currentTimeMillis())
                )
            )
        }
        return list
    }

    fun savePairedDevice(device: PairedDevice) {
        val current = getPairedDevices().filterNot { it.roomCode == device.roomCode }.toMutableList()
        current.add(0, device)
        val arr = JSONArray()
        current.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("roomCode", d.roomCode)
                    put("authToken", d.authToken)
                    put("deviceName", d.deviceName)
                    put("role", d.role)
                    put("pairedAtMillis", d.pairedAtMillis)
                }
            )
        }
        prefs.edit()
            .putString("paired_devices_json", arr.toString())
            .putString("last_active_room", device.roomCode)
            .apply()
    }

    fun removePairedDevice(roomCode: String) {
        val updated = getPairedDevices().filterNot { it.roomCode == roomCode }
        val arr = JSONArray()
        updated.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("roomCode", d.roomCode)
                    put("authToken", d.authToken)
                    put("deviceName", d.deviceName)
                    put("role", d.role)
                    put("pairedAtMillis", d.pairedAtMillis)
                }
            )
        }
        prefs.edit().putString("paired_devices_json", arr.toString()).apply()
    }

    fun getLastActiveRoomCode(): String? = prefs.getString("last_active_room", null)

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
            defaultQuality = prefs.getString("default_quality", "AUTO") ?: "AUTO"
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
