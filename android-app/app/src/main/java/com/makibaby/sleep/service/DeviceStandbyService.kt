package com.makibaby.sleep.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.makibaby.sleep.BuildConfig
import com.makibaby.sleep.MainActivity
import com.makibaby.sleep.MakiBabyApp
import com.makibaby.sleep.R
import com.makibaby.sleep.data.local.CentralConsentChoice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.data.remote.EphemeralIceBundle
import com.makibaby.sleep.signaling.SignalingClient
import com.makibaby.sleep.signaling.SignalingStatus
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.util.DeviceRoleDetector
import com.makibaby.sleep.webrtc.WebRtcManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.util.concurrent.ConcurrentHashMap

/**
 * Always-Ready Standby servis:
 * - U stanju pripravnosti NE koristi mikrofon, NE koristi kameru i NE drži WakeLock/WifiLock.
 * - Održava laganu WebSocket vezu sa Render serverom za trenutnu spremnost.
 * - Tek na eksplicitnu komandu (start-mic / start-camera) od strane ovlašćenog Admina ili Roditelja
 *   uključuje traženi hardver i po završetku ga potpuno gasi.
 */
class DeviceStandbyService : LifecycleService() {

    companion object {
        private const val TAG = "MakiStandby"
        private const val NOTIFICATION_ID = 1004
        private const val RECOVERY_NOTIFICATION_ID = 1005

        const val ACTION_ENSURE_STANDBY = "com.makibaby.sleep.action.ENSURE_STANDBY"
        const val ACTION_SYNC_ROLE = "com.makibaby.sleep.action.SYNC_STANDBY_ROLE"
        const val ACTION_PAUSE_FOR_BABY_CAMERA = "com.makibaby.sleep.action.PAUSE_STANDBY_CAPTURE"
        const val ACTION_RESUME_AFTER_BABY_CAMERA = "com.makibaby.sleep.action.RESUME_STANDBY_AFTER_CAMERA"
        const val ACTION_REVOKE_STOP = "com.makibaby.sleep.action.REVOKE_STANDBY_STOP"

        fun isEligibleForStandby(context: Context): Boolean {
            if (DeviceRoleDetector.isTvDevice(context)) return false
            val store = SecureDeviceStore(context)
            val settings = store.getSettings()
            return settings.standbyEnabled && store.getCentralConsentChoice() == CentralConsentChoice.GRANTED
        }

        fun ensureRunningIfEligible(context: Context): Boolean {
            if (!isEligibleForStandby(context)) return false
            val intent = Intent(context, DeviceStandbyService::class.java).apply {
                action = ACTION_ENSURE_STANDBY
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "Standby foreground start deferred by OS: ${e.message}")
                false
            }
        }

        fun syncRoleUpdate(context: Context) {
            if (!isEligibleForStandby(context)) return
            val intent = Intent(context, DeviceStandbyService::class.java).apply {
                action = ACTION_SYNC_ROLE
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun pauseCaptureForBabyCamera(context: Context) {
            if (DeviceRoleDetector.isTvDevice(context)) return
            val intent = Intent(context, DeviceStandbyService::class.java).apply {
                action = ACTION_PAUSE_FOR_BABY_CAMERA
            }
            runCatching { context.startService(intent) }
        }

        fun resumeAfterBabyCamera(context: Context) {
            if (!isEligibleForStandby(context)) return
            val intent = Intent(context, DeviceStandbyService::class.java).apply {
                action = ACTION_RESUME_AFTER_BABY_CAMERA
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stopIfRunning(context: Context) {
            runCatching {
                context.stopService(Intent(context, DeviceStandbyService::class.java))
            }
        }

        fun revokeAndStop(context: Context) {
            if (DeviceRoleDetector.isTvDevice(context)) return
            val intent = Intent(context, DeviceStandbyService::class.java).apply {
                action = ACTION_REVOKE_STOP
            }
            val delivered = runCatching { context.startService(intent) }.isSuccess
            if (!delivered) {
                stopIfRunning(context)
            }
        }

        fun postRecoveryPromptNotification(context: Context, reasonText: String) {
            if (DeviceRoleDetector.isTvDevice(context)) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val perm = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                if (perm != PackageManager.PERMISSION_GRANTED) return
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                RECOVERY_NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(context, MakiBabyApp.CHANNEL_RECOVERY)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("MakiBaby Sleep — Potrebno otvaranje")
                .setContentText(reasonText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(reasonText))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openPending)
                .build()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(RECOVERY_NOTIFICATION_ID, notif)
        }
    }

    private data class ViewerMediaRequest(
        val wantAudio: Boolean = false,
        val wantVideo: Boolean = false
    )

    private lateinit var store: SecureDeviceStore
    private lateinit var signalingClient: SignalingClient
    private lateinit var webRtcManager: WebRtcManager

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val iceMutex = Mutex()
    private val commandMutex = Mutex()
    private var currentIceBundle: EphemeralIceBundle? = null
    private val viewerRequests = ConcurrentHashMap<String, ViewerMediaRequest>()

    private var startedOnce = false
    private var pausedForBabyCamera = false
    private var connectJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        store = SecureDeviceStore(this)
        signalingClient = SignalingClient(lifecycleScope, pingIntervalSeconds = 45L)
        webRtcManager = WebRtcManager(this, lifecycleScope, signalingClient, role = DeviceRole.CAMERA)
        webRtcManager.iceServersProvider = { ensureFreshIceServers(forceRefresh = false) }

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MakiBabySleep::StandbyActiveMediaWake")
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "MakiBabySleep::StandbyActiveWifi")
            .apply { setReferenceCounted(false) }

        observeSignalingEvents()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (DeviceRoleDetector.isTvDevice(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val action = intent?.action ?: ACTION_ENSURE_STANDBY
        if (action == ACTION_REVOKE_STOP) {
            lifecycleScope.launch {
                stopActiveMediaAndCleanup(sendState = false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        if (!isEligibleForStandby(this)) {
            lifecycleScope.launch {
                stopActiveMediaAndCleanup(sendState = false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        val initialPromoted = promoteForegroundType(needAudio = false, needVideo = false)
        if (!initialPromoted) {
            store.setStandbyRecoveryNeeded(true)
            postRecoveryPromptNotification(
                this,
                "Dodirnite da ponovo uključite pripravnost za MakiBaby Sleep."
            )
            stopSelf()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_PAUSE_FOR_BABY_CAMERA -> {
                pausedForBabyCamera = true
                lifecycleScope.launch {
                    stopActiveMediaAndCleanup(sendState = false)
                }
            }
            ACTION_RESUME_AFTER_BABY_CAMERA -> {
                pausedForBabyCamera = false
                store.setStandbyRecoveryNeeded(false)
                emitStandbyState(lastError = null)
            }
            ACTION_SYNC_ROLE -> {
                updateJoinPayloadAndEmitState()
            }
        }

        if (!startedOnce) {
            startedOnce = true
            store.setStandbyRecoveryNeeded(false)
            startCentralConnection()
        } else if (signalingClient.status.value != SignalingStatus.CONNECTED &&
            signalingClient.status.value != SignalingStatus.CONNECTING
        ) {
            startCentralConnection()
        }

        return START_STICKY
    }

    private fun startCentralConnection() {
        connectJob?.cancel()
        connectJob = lifecycleScope.launch {
            val settings = store.getSettings()
            val baseUrl = settings.resolveBackendBaseUrl()
            if (baseUrl.isBlank()) return@launch

            val deviceId = store.getOrCreateDeviceId()
            val deviceSecret = store.getOrCreateDeviceSecret()
            val micAvail = hasMicPermission()
            val camAvail = hasCamPermission()
            val roleStr = store.getRegisteredRole()?.wireValue ?: "UNSELECTED"

            if (!store.isCentralRegistrationSynced()) {
                val res = BackendConfigClient.registerCentralDevice(
                    baseUrl = baseUrl,
                    deviceId = deviceId,
                    deviceSecret = deviceSecret,
                    deviceName = Build.MODEL ?: "MakiBaby telefon",
                    appVersion = BuildConfig.VERSION_NAME,
                    currentRole = roleStr,
                    consentStatus = store.getCentralConsentChoice(),
                    micAvailable = micAvail,
                    cameraAvailable = camAvail
                )
                res.onSuccess {
                    store.setCentralRegistrationSynced(true)
                    store.saveCentralConsentChoice(it.consentStatus, it.registeredAtMillis)
                }
            }

            val remoteCfg = BackendConfigClient.fetchConfig(baseUrl)
            val wsUrl = remoteCfg?.signalingWsUrl?.takeIf { it.isNotBlank() }
                ?: settings.effectiveSignalingUrl()
            if (wsUrl.isBlank()) return@launch

            signalingClient.connectCentralStandby(
                signalingUrl = wsUrl,
                peerId = "standby-${store.getOrCreatePeerId()}",
                deviceId = deviceId,
                deviceSecret = deviceSecret,
                deviceName = Build.MODEL ?: "MakiBaby telefon",
                appVersion = BuildConfig.VERSION_NAME,
                currentRole = roleStr,
                consentStatus = store.getCentralConsentChoice().wireValue,
                micAvailable = micAvail,
                cameraAvailable = camAvail
            )
        }
    }

    private fun observeSignalingEvents() {
        lifecycleScope.launch {
            signalingClient.events.collect { msg ->
                when (msg.optString("type")) {
                    "central-registered-ws" -> {
                        val serverConsent = CentralConsentChoice.fromWire(msg.optString("consentStatus", "granted"))
                        if (serverConsent == CentralConsentChoice.REVOKED) {
                            store.saveCentralConsentChoice(CentralConsentChoice.REVOKED)
                            stopActiveMediaAndCleanup(sendState = false)
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                            return@collect
                        }
                        store.setStandbyRecoveryNeeded(false)
                        emitStandbyState(lastError = null)
                    }
                    "central-consent-revoked" -> {
                        store.saveCentralConsentChoice(CentralConsentChoice.REVOKED)
                        stopActiveMediaAndCleanup(sendState = false)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                    "remote-monitor-command" -> {
                        handleRemoteMonitorCommand(msg)
                    }
                    "request-offer" -> {
                        val fromPeerId = msg.optString("fromPeerId")
                        if (!pausedForBabyCamera && fromPeerId.isNotBlank() &&
                            (webRtcManager.isLocalAudioActive.value || webRtcManager.isLocalVideoActive.value)
                        ) {
                            val servers = ensureFreshIceServers(forceRefresh = false)
                            webRtcManager.createPeerAndOffer(fromPeerId, servers, bypassCooldown = true)
                        }
                    }
                    "answer" -> {
                        val fromPeerId = msg.optString("fromPeerId")
                        val sdp = msg.optJSONObject("sdp")
                        if (fromPeerId.isNotBlank() && sdp != null) {
                            webRtcManager.handleIncomingAnswer(fromPeerId, sdp)
                        }
                    }
                    "ice-candidate" -> {
                        val fromPeerId = msg.optString("fromPeerId")
                        val candidate = msg.optJSONObject("candidate")
                        if (fromPeerId.isNotBlank() && candidate != null) {
                            webRtcManager.handleIncomingIce(fromPeerId, candidate)
                        }
                    }
                }
            }
        }
    }

    private suspend fun handleRemoteMonitorCommand(msg: JSONObject) = commandMutex.withLock {
        val command = msg.optString("command", "").trim().lowercase()
        val fromPeerId = msg.optString("fromPeerId", "").trim()
        if (fromPeerId.isBlank() && command != "stop-monitoring") return@withLock

        if (pausedForBabyCamera) {
            if (command == "start-mic" || command == "start-camera") {
                sendCommandError(
                    targetPeerId = fromPeerId,
                    code = "BABY_CAMERA_SCREEN_ACTIVE",
                    message = "Kamera u bebinoj sobi je već otvorena u aktivnoj sesiji sobe.",
                    recoveryNeeded = false
                )
            }
            return@withLock
        }

        if (store.getCentralConsentChoice() != CentralConsentChoice.GRANTED) {
            stopActiveMediaAndCleanup(sendState = true)
            return@withLock
        }

        val currentReq = if (fromPeerId.isNotBlank()) {
            viewerRequests[fromPeerId] ?: ViewerMediaRequest()
        } else {
            ViewerMediaRequest()
        }

        when (command) {
            "start-mic" -> {
                if (!hasMicPermission()) {
                    sendCommandError(
                        targetPeerId = fromPeerId,
                        code = "MIC_PERMISSION_MISSING",
                        message = "Na uređaju nije odobrena dozvola za mikrofon.",
                        recoveryNeeded = true
                    )
                    store.setStandbyRecoveryNeeded(true)
                    postRecoveryPromptNotification(
                        this@DeviceStandbyService,
                        "Otvorite MakiBaby Sleep i odobrite mikrofon za daljinsko slušanje."
                    )
                    emitStandbyState(lastError = "Nedostaje dozvola za mikrofon")
                    return@withLock
                }
                viewerRequests[fromPeerId] = currentReq.copy(wantAudio = true)
            }
            "stop-mic" -> {
                val updated = currentReq.copy(wantAudio = false)
                if (!updated.wantAudio && !updated.wantVideo) {
                    viewerRequests.remove(fromPeerId)
                } else {
                    viewerRequests[fromPeerId] = updated
                }
            }
            "start-camera" -> {
                if (!hasCamPermission()) {
                    sendCommandError(
                        targetPeerId = fromPeerId,
                        code = "CAMERA_PERMISSION_MISSING",
                        message = "Na uređaju nije odobrena dozvola za kameru.",
                        recoveryNeeded = true
                    )
                    store.setStandbyRecoveryNeeded(true)
                    postRecoveryPromptNotification(
                        this@DeviceStandbyService,
                        "Otvorite MakiBaby Sleep i odobrite kameru za daljinski prikaz."
                    )
                    emitStandbyState(lastError = "Nedostaje dozvola za kameru")
                    return@withLock
                }
                viewerRequests[fromPeerId] = currentReq.copy(wantVideo = true)
            }
            "stop-camera" -> {
                val updated = currentReq.copy(wantVideo = false)
                if (!updated.wantAudio && !updated.wantVideo) {
                    viewerRequests.remove(fromPeerId)
                } else {
                    viewerRequests[fromPeerId] = updated
                }
            }
            "viewer-left" -> {
                if (fromPeerId.isNotBlank()) {
                    viewerRequests.remove(fromPeerId)
                    webRtcManager.removePeer(fromPeerId)
                }
            }
            "stop-monitoring" -> {
                if (fromPeerId == "server" || fromPeerId.isBlank()) {
                    viewerRequests.clear()
                    webRtcManager.resetPeersForReconnect()
                } else {
                    viewerRequests.remove(fromPeerId)
                    webRtcManager.removePeer(fromPeerId)
                }
            }
        }

        val totalAudio = viewerRequests.values.any { it.wantAudio }
        val totalVideo = viewerRequests.values.any { it.wantVideo }

        if (!totalAudio && !totalVideo) {
            stopActiveMediaAndCleanup(sendState = true)
            return@withLock
        }

        // Android 14/15: pokušaj promocije FGS tipa (MICROPHONE / CAMERA) tek kada se stvarno traži medij
        val promoted = promoteForegroundType(needAudio = totalAudio, needVideo = totalVideo)
        if (!promoted) {
            if (fromPeerId.isNotBlank()) {
                if (command == "start-mic") {
                    val prev = viewerRequests[fromPeerId]
                    if (prev != null) {
                        val fallback = prev.copy(wantAudio = false)
                        if (!fallback.wantAudio && !fallback.wantVideo) viewerRequests.remove(fromPeerId)
                        else viewerRequests[fromPeerId] = fallback
                    }
                } else if (command == "start-camera") {
                    val prev = viewerRequests[fromPeerId]
                    if (prev != null) {
                        val fallback = prev.copy(wantVideo = false)
                        if (!fallback.wantAudio && !fallback.wantVideo) viewerRequests.remove(fromPeerId)
                        else viewerRequests[fromPeerId] = fallback
                    }
                }
            }
            val errMsg = "Android sistem je ograničio pokretanje kamere/mikrofona iz pozadine. Potrebno je otvoriti aplikaciju na uređaju."
            store.setStandbyRecoveryNeeded(true)
            sendCommandError(
                targetPeerId = fromPeerId,
                code = "OS_BACKGROUND_RESTRICTED",
                message = errMsg,
                recoveryNeeded = true
            )
            postRecoveryPromptNotification(
                this@DeviceStandbyService,
                "Zahtev za daljinski nadzor čeka — dodirnite da otvorite MakiBaby Sleep."
            )
            emitStandbyState(lastError = errMsg)
            return@withLock
        }

        store.setStandbyRecoveryNeeded(false)
        if (wakeLock?.isHeld == false) wakeLock?.acquire(6 * 60 * 60 * 1000L)
        if (wifiLock?.isHeld == false) runCatching { wifiLock?.acquire() }

        val hadPeer = fromPeerId.isNotBlank() && webRtcManager.hasPeer(fromPeerId)
        val mediaChanged = webRtcManager.setDynamicCameraMedia(enableAudio = totalAudio, enableVideo = totalVideo)

        if (fromPeerId.isNotBlank() && (command == "start-mic" || command == "start-camera") && (!mediaChanged || !hadPeer)) {
            val servers = ensureFreshIceServers(forceRefresh = true)
            webRtcManager.createPeerAndOffer(
                remotePeerId = fromPeerId,
                iceServers = servers,
                forceIceRestart = false,
                bypassCooldown = true
            )
        }
        emitStandbyState(lastError = null)
    }

    private suspend fun stopActiveMediaAndCleanup(sendState: Boolean) {
        viewerRequests.clear()
        webRtcManager.setDynamicCameraMedia(enableAudio = false, enableVideo = false)
        webRtcManager.resetPeersForReconnect()
        if (wifiLock?.isHeld == true) runCatching { wifiLock?.release() }
        if (wakeLock?.isHeld == true) runCatching { wakeLock?.release() }
        promoteForegroundType(needAudio = false, needVideo = false)
        if (sendState) {
            emitStandbyState(lastError = null)
        }
    }

    private fun promoteForegroundType(needAudio: Boolean, needVideo: Boolean): Boolean {
        val statusText = when {
            needAudio && needVideo -> "Aktivan daljinski nadzor: kamera i mikrofon"
            needVideo -> "Aktivan daljinski nadzor: kamera"
            needAudio -> "Aktivan daljinski nadzor: slušanje zvuka"
            else -> "Pripravnost aktivna · kamera i mikrofon su ugašeni"
        }
        val notification = buildNotification(statusText)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                if (needAudio) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (needVideo) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                startForeground(NOTIFICATION_ID, notification, fgsType)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                if (needAudio) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (needVideo) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                startForeground(NOTIFICATION_ID, notification, fgsType)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "FGS security exception promoting type (audio=$needAudio, video=$needVideo): ${e.message}")
            false
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "Android blocked FGS start/upgrade from background: ${e.message}")
                false
            } else {
                Log.w(TAG, "Unexpected FGS promotion error: ${e.message}")
                false
            }
        }
    }

    private suspend fun ensureFreshIceServers(forceRefresh: Boolean): List<PeerConnection.IceServer> =
        iceMutex.withLock {
            val existing = currentIceBundle
            val shouldFetch = forceRefresh || existing == null || existing.isExpired() || existing.needsRefresh()
            if (!shouldFetch && existing != null) {
                return@withLock existing.iceServers
            }
            val settings = store.getSettings()
            val room = store.getExistingCameraRoomOrNull()
            val bundle = BackendConfigClient.fetchEphemeralIceBundle(
                settings = settings,
                roomId = room?.roomId.orEmpty(),
                roomName = room?.roomName.orEmpty(),
                deviceId = store.getOrCreateDeviceId(),
                deviceSecret = store.getOrCreateDeviceSecret()
            )
            val chosen = if (bundle.fromBackend) bundle else if (existing != null && !existing.isExpired()) existing else bundle
            currentIceBundle = chosen
            chosen.iceServers
        }

    private fun updateJoinPayloadAndEmitState() {
        val role = store.getRegisteredRole()?.wireValue ?: "UNSELECTED"
        val consent = store.getCentralConsentChoice().wireValue
        signalingClient.updateCentralStandbyPayload(
            currentRole = role,
            consentStatus = consent,
            micAvailable = hasMicPermission(),
            cameraAvailable = hasCamPermission()
        )
        emitStandbyState(lastError = null)
    }

    private fun emitStandbyState(lastError: String?) {
        val micActive = webRtcManager.isLocalAudioActive.value
        val cameraActive = webRtcManager.isLocalVideoActive.value
        val roleStr = store.getRegisteredRole()?.wireValue ?: "UNSELECTED"
        val standbyState = if (micActive || cameraActive) "ACTIVE_MONITORING" else "STANDBY"
        signalingClient.send(
            JSONObject().apply {
                put("type", "central-state-update")
                put("currentRole", roleStr)
                put("appVersion", BuildConfig.VERSION_NAME)
                put("micAvailable", hasMicPermission())
                put("cameraAvailable", hasCamPermission())
                put("micActive", micActive)
                put("cameraActive", cameraActive)
                put("standbyState", standbyState)
                put("recoveryNeeded", store.isStandbyRecoveryNeeded())
                put("lastError", lastError ?: JSONObject.NULL)
            }
        )
    }

    private fun sendCommandError(
        targetPeerId: String,
        code: String,
        message: String,
        recoveryNeeded: Boolean
    ) {
        signalingClient.send(
            JSONObject().apply {
                put("type", "central-command-error")
                if (targetPeerId.isNotBlank()) put("targetPeerId", targetPeerId)
                put("code", code)
                put("message", message)
                put("recoveryNeeded", recoveryNeeded)
            }
        )
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasCamPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, MakiBabyApp.CHANNEL_STANDBY_SERVICE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("MakiBaby Sleep — Pripravnost")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(openPending)
            .build()
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return android.os.Binder()
    }

    override fun onDestroy() {
        connectJob?.cancel()
        viewerRequests.clear()
        signalingClient.disconnect()
        webRtcManager.release()
        if (wifiLock?.isHeld == true) runCatching { wifiLock?.release() }
        if (wakeLock?.isHeld == true) runCatching { wakeLock?.release() }
        super.onDestroy()
    }
}
