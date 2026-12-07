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

    suspend fun fetchEphemeralIceServers(
        settings: MonitorSettings,
        roomCode: String,
        authToken: String,
        deviceId: String
    ): List<PeerConnection.IceServer> = withContext(Dispatchers.IO) {
        val baseUrl = settings.resolveBackendBaseUrl()
        val fetched = if (baseUrl.isNotBlank()) {
            runCatching {
                val payload = JSONObject().apply {
                    put("roomCode", roomCode)
                    put("authToken", authToken)
                    put("deviceId", deviceId)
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
                    servers.takeIf { it.isNotEmpty() }
                }
            }.getOrNull()
        } else {
            null
        }

        if (fetched != null) return@withContext fetched

        // Fallback to admin-configured STUN/TURN or public Google STUN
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
        fallback
    }

    suspend fun registerDevice(
        baseUrl: String,
        roomCode: String,
        authToken: String,
        deviceId: String,
        deviceSecret: String,
        requestedRole: DeviceRole,
        deviceName: String,
        isTv: Boolean
    ): Result<DeviceRole> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) return@withContext Result.success(requestedRole)
        runCatching {
            val payload = JSONObject().apply {
                put("roomCode", roomCode)
                put("authToken", authToken)
                put("deviceId", deviceId)
                put("deviceSecret", deviceSecret)
                put("role", requestedRole.wireValue)
                put("deviceName", deviceName)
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
                    throw IllegalStateException(obj.optString("error", "Registracija uređaja nije uspela."))
                }
                DeviceRole.fromWire(obj.optString("role")) ?: requestedRole
            }
        }
    }

    suspend fun createCastSession(
        baseUrl: String,
        roomCode: String,
        authToken: String,
        actorDeviceId: String
    ): Result<CastSessionInfo> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) return@withContext Result.failure(IllegalStateException("Backend URL nije podešen."))
        runCatching {
            val payload = JSONObject().apply {
                put("roomCode", roomCode)
                put("authToken", authToken)
                put("actorDeviceId", actorDeviceId)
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
                    roomCode = obj.getString("roomCode"),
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
