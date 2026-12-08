package com.makibaby.sleep.data.remote

import com.makibaby.sleep.data.local.CentralConsentChoice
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
import java.net.URLEncoder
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
    val source: String,
    val usernameRequired: Boolean = false
)

data class AdminAuthSession(
    val token: String,
    val sessionId: String,
    val username: String,
    val expiresAtMillis: Long
)

data class CentralDeviceSummary(
    val deviceId: String,
    val deviceName: String,
    val deviceType: String,
    val appVersion: String,
    val currentRole: String,
    val registeredAtMillis: Long,
    val consentStatus: CentralConsentChoice,
    val lastActivityMillis: Long,
    val lastServerCommAtMillis: Long,
    val online: Boolean,
    val standbyState: String,
    val micActive: Boolean,
    val cameraActive: Boolean,
    val micAvailable: Boolean,
    val cameraAvailable: Boolean,
    val recoveryNeeded: Boolean,
    val lastError: String?,
    val activeAdminViewers: Int
)

data class AdminDevicesResponse(
    val devices: List<CentralDeviceSummary>,
    val totalConsented: Int,
    val onlineCount: Int,
    val standbyCount: Int,
    val activeMonitoringCount: Int
)

data class CentralRegistrationResult(
    val deviceId: String,
    val deviceName: String,
    val registeredAtMillis: Long,
    val consentStatus: CentralConsentChoice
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

    fun parseCentralDeviceJson(obj: JSONObject): CentralDeviceSummary {
        return CentralDeviceSummary(
            deviceId = obj.optString("deviceId", ""),
            deviceName = obj.optString("deviceName", "MakiBaby uređaj"),
            deviceType = obj.optString("deviceType", "ANDROID_PHONE"),
            appVersion = obj.optString("appVersion", "2.0.0"),
            currentRole = obj.optString("currentRole", "UNSELECTED"),
            registeredAtMillis = obj.optLong("registeredAt", 0L),
            consentStatus = CentralConsentChoice.fromWire(obj.optString("consentStatus", "pending")),
            lastActivityMillis = obj.optLong("lastActivity", 0L),
            lastServerCommAtMillis = obj.optLong("lastServerCommAt", 0L),
            online = obj.optBoolean("online", false),
            standbyState = obj.optString("standbyState", "OFFLINE"),
            micActive = obj.optBoolean("micActive", false),
            cameraActive = obj.optBoolean("cameraActive", false),
            micAvailable = obj.optBoolean("micAvailable", false),
            cameraAvailable = obj.optBoolean("cameraAvailable", false),
            recoveryNeeded = obj.optBoolean("recoveryNeeded", false),
            lastError = obj.optString("lastError", "").takeIf { it.isNotBlank() && it != "null" },
            activeAdminViewers = obj.optInt("activeAdminViewers", 0)
        )
    }

    private fun parseIceServersFromResponse(body: String, now: Long): EphemeralIceBundle? {
        val obj = JSONObject(body)
        val arr = obj.optJSONArray("iceServers") ?: return null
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
        return servers.takeIf { it.isNotEmpty() }?.let { list ->
            EphemeralIceBundle(
                iceServers = list,
                fetchedAtMillis = now,
                expiresInSec = expiresInSec,
                fromBackend = true
            )
        }
    }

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
                    parseIceServersFromResponse(body, now)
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

    suspend fun fetchAdminIceBundle(
        settings: MonitorSettings,
        adminToken: String,
        targetDeviceId: String
    ): EphemeralIceBundle = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val baseUrl = settings.resolveBackendBaseUrl()
        val fetched = if (baseUrl.isNotBlank() && adminToken.isNotBlank()) {
            runCatching {
                val payload = JSONObject().put("targetDeviceId", targetDeviceId)
                val req = Request.Builder()
                    .url("$baseUrl/api/ice-credentials")
                    .header("Authorization", "Bearer $adminToken")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    parseIceServersFromResponse(body, now)
                }
            }.getOrNull()
        } else {
            null
        }

        if (fetched != null) return@withContext fetched

        EphemeralIceBundle(
            iceServers = listOf(
                PeerConnection.IceServer.builder(settings.stunUrl.ifBlank { "stun:stun.l.google.com:19302" }).createIceServer(),
                PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
            ),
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

    suspend fun registerCentralDevice(
        baseUrl: String,
        deviceId: String,
        deviceSecret: String,
        deviceName: String,
        appVersion: String,
        currentRole: String,
        consentStatus: CentralConsentChoice,
        micAvailable: Boolean,
        cameraAvailable: Boolean
    ): Result<CentralRegistrationResult> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Adresa servera nije podešena."))
        }
        runCatching {
            val payload = JSONObject().apply {
                put("deviceId", deviceId)
                put("deviceSecret", deviceSecret)
                put("deviceName", deviceName)
                put("deviceType", "ANDROID_PHONE")
                put("appVersion", appVersion)
                put("currentRole", currentRole)
                put("consentStatus", consentStatus.wireValue)
                put("micAvailable", micAvailable)
                put("cameraAvailable", cameraAvailable)
            }
            val req = Request.Builder()
                .url("$cleanBase/api/central/register")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Centralna registracija nije uspela."))
                }
                CentralRegistrationResult(
                    deviceId = obj.optString("deviceId", deviceId),
                    deviceName = obj.optString("deviceName", deviceName),
                    registeredAtMillis = obj.optLong("registeredAt", System.currentTimeMillis()),
                    consentStatus = CentralConsentChoice.fromWire(obj.optString("consentStatus", consentStatus.wireValue))
                )
            }
        }
    }

    suspend fun updateCentralConsent(
        baseUrl: String,
        deviceId: String,
        deviceSecret: String,
        consentStatus: CentralConsentChoice
    ): Result<CentralConsentChoice> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Adresa servera nije podešena."))
        }
        runCatching {
            val payload = JSONObject().apply {
                put("deviceId", deviceId)
                put("deviceSecret", deviceSecret)
                put("consentStatus", consentStatus.wireValue)
            }
            val req = Request.Builder()
                .url("$cleanBase/api/central/consent")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Izmena saglasnosti nije uspela."))
                }
                CentralConsentChoice.fromWire(obj.optString("consentStatus", consentStatus.wireValue))
            }
        }
    }

    suspend fun updateCentralStatus(
        baseUrl: String,
        deviceId: String,
        deviceSecret: String,
        appVersion: String,
        currentRole: String,
        micAvailable: Boolean,
        cameraAvailable: Boolean,
        standbyState: String,
        micActive: Boolean,
        cameraActive: Boolean,
        recoveryNeeded: Boolean,
        lastError: String? = null
    ): Result<CentralConsentChoice> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Adresa servera nije podešena."))
        }
        runCatching {
            val payload = JSONObject().apply {
                put("deviceId", deviceId)
                put("deviceSecret", deviceSecret)
                put("appVersion", appVersion)
                put("currentRole", currentRole)
                put("micAvailable", micAvailable)
                put("cameraAvailable", cameraAvailable)
                put("standbyState", standbyState)
                put("micActive", micActive)
                put("cameraActive", cameraActive)
                put("recoveryNeeded", recoveryNeeded)
                put("lastError", lastError ?: JSONObject.NULL)
            }
            val req = Request.Builder()
                .url("$cleanBase/api/central/status")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Ažuriranje statusa nije uspelo."))
                }
                CentralConsentChoice.fromWire(obj.optString("consentStatus", "pending"))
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
                    source = obj.optString("source", "unclaimed"),
                    usernameRequired = obj.optBoolean("usernameRequired", false)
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

    suspend fun adminAuthenticate(
        baseUrl: String,
        username: String,
        password: String,
        claim: Boolean
    ): Result<AdminAuthSession> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Adresa servera nije podešena."))
        }
        val endpoint = if (claim) "/api/admin/claim" else "/api/admin/login"
        runCatching {
            val payload = JSONObject().apply {
                put("username", username.trim().ifBlank { "admin" })
                put("password", password)
            }
            val req = Request.Builder()
                .url("$cleanBase$endpoint")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Prijava nije uspela."))
                }
                AdminAuthSession(
                    token = obj.getString("token"),
                    sessionId = obj.optString("sessionId", ""),
                    username = obj.optString("username", username.ifBlank { "admin" }),
                    expiresAtMillis = obj.optLong("expiresAt", System.currentTimeMillis() + 12 * 3600 * 1000L)
                )
            }
        }
    }

    suspend fun adminValidateSession(baseUrl: String, token: String): Result<AdminAuthSession> =
        withContext(Dispatchers.IO) {
            val cleanBase = baseUrl.trim().trimEnd('/')
            if (cleanBase.isBlank() || token.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Nedostaje sesija."))
            }
            runCatching {
                val req = Request.Builder()
                    .url("$cleanBase/api/admin/session")
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val obj = JSONObject(resp.body?.string() ?: "{}")
                    if (!resp.isSuccessful) {
                        throw IllegalStateException(obj.optString("error", "Sesija nije važeća."))
                    }
                    AdminAuthSession(
                        token = token,
                        sessionId = obj.optString("sessionId", ""),
                        username = obj.optString("username", "admin"),
                        expiresAtMillis = obj.optLong("expiresAt", 0L)
                    )
                }
            }
        }

    suspend fun adminLogout(baseUrl: String, token: String): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank() || token.isBlank()) return@withContext Result.success(Unit)
        runCatching {
            val req = Request.Builder()
                .url("$cleanBase/api/admin/logout")
                .header("Authorization", "Bearer $token")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { Unit }
        }
    }

    suspend fun adminRevokeOtherSessions(baseUrl: String, token: String, revokeAll: Boolean): Result<Int> =
        withContext(Dispatchers.IO) {
            val cleanBase = baseUrl.trim().trimEnd('/')
            if (cleanBase.isBlank() || token.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Sesija nije aktivna."))
            }
            runCatching {
                val payload = JSONObject().put("revokeAll", revokeAll)
                val req = Request.Builder()
                    .url("$cleanBase/api/admin/sessions/revoke")
                    .header("Authorization", "Bearer $token")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val obj = JSONObject(resp.body?.string() ?: "{}")
                    if (!resp.isSuccessful) {
                        throw IllegalStateException(obj.optString("error", "Opoziv sesija nije uspeo."))
                    }
                    obj.optInt("revokedCount", 0)
                }
            }
        }

    suspend fun adminListDevices(
        baseUrl: String,
        token: String,
        filter: String = "all",
        query: String = ""
    ): Result<AdminDevicesResponse> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank() || token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Potrebna je administratorska prijava."))
        }
        runCatching {
            val encFilter = URLEncoder.encode(filter, "UTF-8")
            val encQuery = URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("$cleanBase/api/admin/devices?filter=$encFilter&q=$encQuery")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Učitavanje uređaja nije uspelo."))
                }
                val arr = obj.optJSONArray("devices")
                val list = mutableListOf<CentralDeviceSummary>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        list.add(parseCentralDeviceJson(arr.getJSONObject(i)))
                    }
                }
                val summary = obj.optJSONObject("summary")
                AdminDevicesResponse(
                    devices = list,
                    totalConsented = summary?.optInt("totalConsented", list.size) ?: list.size,
                    onlineCount = summary?.optInt("onlineCount", list.count { it.online }) ?: list.count { it.online },
                    standbyCount = summary?.optInt("standbyCount", 0) ?: 0,
                    activeMonitoringCount = summary?.optInt("activeMonitoringCount", 0) ?: 0
                )
            }
        }
    }

    suspend fun adminGetDevice(
        baseUrl: String,
        token: String,
        deviceId: String
    ): Result<CentralDeviceSummary> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        runCatching {
            val encId = URLEncoder.encode(deviceId, "UTF-8")
            val req = Request.Builder()
                .url("$cleanBase/api/admin/devices/$encId")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Uređaj nije dostupan."))
                }
                parseCentralDeviceJson(obj.getJSONObject("device"))
            }
        }
    }

    suspend fun adminRenameDevice(
        baseUrl: String,
        token: String,
        deviceId: String,
        newName: String
    ): Result<CentralDeviceSummary> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        runCatching {
            val encId = URLEncoder.encode(deviceId, "UTF-8")
            val payload = JSONObject().put("deviceName", newName.trim())
            val req = Request.Builder()
                .url("$cleanBase/api/admin/devices/$encId/rename")
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Preimenovanje nije uspelo."))
                }
                parseCentralDeviceJson(obj.getJSONObject("device"))
            }
        }
    }

    suspend fun adminRevokeDevice(
        baseUrl: String,
        token: String,
        deviceId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        runCatching {
            val encId = URLEncoder.encode(deviceId, "UTF-8")
            val req = Request.Builder()
                .url("$cleanBase/api/admin/devices/$encId/revoke")
                .header("Authorization", "Bearer $token")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Opoziv pristupa nije uspeo."))
                }
            }
        }
    }

    suspend fun adminSendDeviceCommand(
        baseUrl: String,
        token: String,
        deviceId: String,
        command: String,
        viewerPeerId: String
    ): Result<CentralDeviceSummary> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        runCatching {
            val encId = URLEncoder.encode(deviceId, "UTF-8")
            val payload = JSONObject().apply {
                put("command", command)
                put("viewerPeerId", viewerPeerId)
            }
            val req = Request.Builder()
                .url("$cleanBase/api/admin/devices/$encId/command")
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Komanda nije uspela."))
                }
                parseCentralDeviceJson(obj.getJSONObject("device"))
            }
        }
    }
}
