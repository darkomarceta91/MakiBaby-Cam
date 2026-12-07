package com.makibaby.sleep.data.remote

import com.makibaby.sleep.data.local.MonitorSettings
import com.makibaby.sleep.util.DeviceRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.util.concurrent.TimeUnit

data class RemoteBackendConfig(
    val signalingWsUrl: String,
    val apiBaseUrl: String,
    val iceEndpoint: String,
    val castAppId: String,
    val castEnabled: Boolean,
    val turnConfigured: Boolean
)

data class DeviceRegistrationResult(
    val role: DeviceRole,
    val status: String,
    val roomId: String,
    val roomName: String
)

data class CastSessionInfo(
    val castToken: String,
    val castSessionId: String,
    val roomCode: String,
    val signalingWsUrl: String,
    val iceEndpoint: String
)

data class AdminPinStatus(
    val pinConfigured: Boolean,
    val source: String
)

data class EphemeralIceBundle(
    val iceServers: List<PeerConnection.IceServer>,
    val fetchedAtMillis: Long,
    val expiresInSec: Int,
    val fromBackend: Boolean
) {
    fun needsRefresh(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val elapsedSec = ((nowMillis - fetchedAtMillis) / 1000L).coerceAtLeast(0L)
        if (!fromBackend) {
            return elapsedSec >= 180L
        }
        val safeWindowSec = minOf((expiresInSec - 600).coerceAtLeast(60), (expiresInSec * 0.78).toInt().coerceAtLeast(60))
        return elapsedSec >= safeWindowSec
    }

    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (!fromBackend) return false
        val elapsedSec = ((nowMillis - fetchedAtMillis) / 1000L).coerceAtLeast(0L)
        return elapsedSec >= (expiresInSec - 30).coerceAtLeast(30)
    }
}

object BackendConfigClient {

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(35, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun fetchConfig(baseUrl: String): RemoteBackendConfig? = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) return@withContext null
        runCatching {
            val req = Request.Builder().url("$cleanBase/api/config").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string() ?: return@use null
                val obj = JSONObject(body)
                RemoteBackendConfig(
                    signalingWsUrl = obj.optString("signalingWsUrl", ""),
                    apiBaseUrl = obj.optString("apiBaseUrl", cleanBase),
                    iceEndpoint = obj.optString("iceEndpoint", "$cleanBase/api/ice-credentials"),
                    castAppId = obj.optString("castAppId", ""),
                    castEnabled = obj.optBoolean("castEnabled", false),
                    turnConfigured = obj.optBoolean("turnConfigured", false)
                )
            }
        }.getOrNull()
    }

    suspend fun fetchEphemeralIceBundle(
        settings: MonitorSettings,
        roomId: String,
        roomName: String,
        deviceId: String,
        deviceSecret: String
    ): EphemeralIceBundle = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val baseUrl = settings.resolveBackendBaseUrl()
        val fetched = if (baseUrl.isNotBlank()) {
            runCatching {
                val payload = JSONObject().apply {
                    if (roomId.isNotBlank()) put("roomId", roomId)
                    if (roomName.isNotBlank()) put("roomName", roomName)
                    put("deviceId", deviceId)
                    put("deviceSecret", deviceSecret)
                }
                val req = Request.Builder()
                    .url("$baseUrl/api/ice-credentials")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    val obj = JSONObject(body)
                    val arr = obj.optJSONArray("iceServers") ?: return@use null
                    val expiresInSec = obj.optInt("expiresInSec", 3600).coerceAtLeast(60)
                    val servers = mutableListOf<PeerConnection.IceServer>()
                    for (i in 0 until arr.length()) {
                        val item = arr.getJSONObject(i)
                        val urls = mutableListOf<String>()
                        val urlsAny = item.opt("urls")
                        if (urlsAny is String) {
                            urls.add(urlsAny)
                        } else {
                            val urlsArr = item.optJSONArray("urls")
                            if (urlsArr != null) {
                                for (j in 0 until urlsArr.length()) {
                                    urls.add(urlsArr.getString(j))
                                }
                            }
                        }
                        if (urls.isNotEmpty()) {
                            val builder = PeerConnection.IceServer.builder(urls)
                            val user = item.optString("username", "")
                            val cred = item.optString("credential", "")
                            if (user.isNotBlank()) builder.setUsername(user)
                            if (cred.isNotBlank()) builder.setPassword(cred)
                            servers.add(builder.createIceServer())
                        }
                    }
                    servers.takeIf { it.isNotEmpty() }?.let { list ->
                        EphemeralIceBundle(
                            iceServers = list,
                            fetchedAtMillis = now,
                            expiresInSec = expiresInSec,
                            fromBackend = true
                        )
                    }
                }
            }.getOrNull()
        } else {
            null
        }

        if (fetched != null) return@withContext fetched

        val fallback = mutableListOf(
            PeerConnection.IceServer.builder(settings.stunUrl.ifBlank { "stun:stun.l.google.com:19302" }).createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        )
        if (settings.hasTurnCredentials()) {
            fallback.add(
                PeerConnection.IceServer.builder(settings.turnUrl.trim())
                    .setUsername(settings.turnUsername.trim())
                    .setPassword(settings.turnPassword)
                    .createIceServer()
            )
        }
        EphemeralIceBundle(
            iceServers = fallback,
            fetchedAtMillis = now,
            expiresInSec = 300,
            fromBackend = false
        )
    }

    suspend fun fetchEphemeralIceServers(
        settings: MonitorSettings,
        roomId: String,
        roomName: String,
        deviceId: String,
        deviceSecret: String
    ): List<PeerConnection.IceServer> {
        return fetchEphemeralIceBundle(settings, roomId, roomName, deviceId, deviceSecret).iceServers
    }

    suspend fun registerDevice(
        baseUrl: String,
        roomId: String,
        roomName: String,
        deviceId: String,
        deviceSecret: String,
        requestedRole: DeviceRole,
        deviceName: String,
        isTv: Boolean
    ): Result<DeviceRegistrationResult> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) {
            return@withContext Result.success(
                DeviceRegistrationResult(
                    role = requestedRole,
                    status = "pending",
                    roomId = roomId,
                    roomName = roomName
                )
            )
        }
        runCatching {
            val payload = JSONObject().apply {
                if (roomId.isNotBlank()) put("roomId", roomId)
                put("roomName", roomName)
                put("deviceId", deviceId)
                put("deviceSecret", deviceSecret)
                put("role", requestedRole.wireValue)
                put("deviceName", deviceName)
                put("deviceType", if (isTv) "ANDROID_TV" else "ANDROID_PHONE")
                put("capabilities", JSONObject().put("isTv", isTv))
            }
            val req = Request.Builder()
                .url("$cleanBase/api/devices/register")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val text = resp.body?.string() ?: "{}"
                val obj = JSONObject(text)
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Povezivanje sa sobom nije uspelo."))
                }
                DeviceRegistrationResult(
                    role = DeviceRole.fromWire(obj.optString("role")) ?: requestedRole,
                    status = obj.optString("status", "pending"),
                    roomId = obj.optString("roomId", roomId),
                    roomName = obj.optString("roomName", roomName)
                )
            }
        }
    }

    suspend fun createCastSession(
        baseUrl: String,
        roomId: String,
        roomName: String,
        actorDeviceId: String,
        actorSecret: String
    ): Result<CastSessionInfo> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) return@withContext Result.failure(IllegalStateException("Backend URL nije podešen."))
        runCatching {
            val payload = JSONObject().apply {
                if (roomId.isNotBlank()) put("roomId", roomId)
                put("roomName", roomName)
                put("actorDeviceId", actorDeviceId)
                put("actorSecret", actorSecret)
            }
            val req = Request.Builder()
                .url("$cleanBase/api/cast/session")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Cast sesija nije odobrena."))
                }
                CastSessionInfo(
                    castToken = obj.getString("castToken"),
                    castSessionId = obj.getString("castSessionId"),
                    roomCode = obj.optString("roomName", obj.optString("roomCode", roomName)),
                    signalingWsUrl = obj.getString("signalingWsUrl"),
                    iceEndpoint = obj.getString("iceEndpoint")
                )
            }
        }
    }

    suspend fun getAdminStatus(baseUrl: String): AdminPinStatus? = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) return@withContext null
        runCatching {
            val req = Request.Builder().url("$cleanBase/api/admin/status").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val obj = JSONObject(resp.body?.string() ?: "{}")
                AdminPinStatus(
                    pinConfigured = obj.optBoolean("pinConfigured", false),
                    source = obj.optString("source", "unclaimed")
                )
            }
        }.getOrNull()
    }

    suspend fun claimOrVerifyAdminPin(baseUrl: String, pin: String, claim: Boolean): Result<String> =
        withContext(Dispatchers.IO) {
            val cleanBase = baseUrl.trim().trimEnd('/')
            if (cleanBase.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Adresa servera nije podešena."))
            }
            val endpoint = if (claim) "/api/admin/claim" else "/api/admin/verify"
            runCatching {
                val payload = JSONObject().put("pin", pin)
                val req = Request.Builder()
                    .url("$cleanBase$endpoint")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val obj = JSONObject(resp.body?.string() ?: "{}")
                    if (!resp.isSuccessful) {
                        throw IllegalStateException(obj.optString("error", "Neispravan PIN."))
                    }
                    obj.getString("token")
                }
            }
        }
}
