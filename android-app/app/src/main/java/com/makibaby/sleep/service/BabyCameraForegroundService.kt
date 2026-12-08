package com.makibaby.sleep.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.makibaby.sleep.MainActivity
import com.makibaby.sleep.MakiBabyApp
import com.makibaby.sleep.R
import com.makibaby.sleep.audio.LullabyPlayer
import com.makibaby.sleep.data.local.BlockedRoomDevice
import com.makibaby.sleep.data.local.CameraPowerPreset
import com.makibaby.sleep.data.local.PendingAccessRequest
import com.makibaby.sleep.data.local.RoomViewerDevice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.local.SleepDatabase
import com.makibaby.sleep.data.local.SleepEventEntity
import com.makibaby.sleep.data.local.SleepSessionEntity
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.data.remote.EphemeralIceBundle
import com.makibaby.sleep.BuildConfig
import com.makibaby.sleep.detection.AudioSoundDetector
import com.makibaby.sleep.detection.MotionDetector
import com.makibaby.sleep.detection.NightVisionProcessor
import com.makibaby.sleep.notification.NotificationHelper
import com.makibaby.sleep.signaling.SignalingClient
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.util.EnvironmentSensors
import com.makibaby.sleep.webrtc.VideoFrameProcessor
import com.makibaby.sleep.webrtc.VideoQualityPreset
import com.makibaby.sleep.webrtc.WebRtcManager
import org.webrtc.VideoFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.webrtc.PeerConnection

class BabyCameraForegroundService : LifecycleService() {

    inner class LocalBinder : Binder() {
        fun getService(): BabyCameraForegroundService = this@BabyCameraForegroundService
    }

    private val binder = LocalBinder()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val iceMutex = Mutex()
    private var currentIceBundle: EphemeralIceBundle? = null

    lateinit var store: SecureDeviceStore
    lateinit var db: SleepDatabase
    lateinit var signalingClient: SignalingClient
    lateinit var webRtcManager: WebRtcManager
    lateinit var soundDetector: AudioSoundDetector
    lateinit var motionDetector: MotionDetector
    lateinit var lullabyPlayer: LullabyPlayer

    private var currentSessionId: Long? = null
    private var sessionStartMillis: Long = 0L
    private var startBatteryPercent: Int = -1
    private var soundAlertsCount = 0
    private var motionAlertsCount = 0
    private var interruptionsCount = 0
    private var restorationsCount = 0
    private var batteryWarningsCount = 0
    private var lowBatteryAlertSent = false
    private var previousVideoPresetBeforeSaver: VideoQualityPreset? = null
    private var startedOnce = false

    @Volatile
    var nightVisionEnabled: Boolean = false

    private val _roomName = MutableStateFlow("")
    val roomName = _roomName.asStateFlow()

    private val _roomId = MutableStateFlow("")
    val roomId = _roomId.asStateFlow()

    private val _connectedParentsCount = MutableStateFlow(0)
    val connectedParentsCount = _connectedParentsCount.asStateFlow()

    private val _connectedViewers = MutableStateFlow<List<RoomViewerDevice>>(emptyList())
    val connectedViewers = _connectedViewers.asStateFlow()

    private val _pendingRequests = MutableStateFlow<List<PendingAccessRequest>>(emptyList())
    val pendingRequests = _pendingRequests.asStateFlow()

    private val _blockedDevices = MutableStateFlow<List<BlockedRoomDevice>>(emptyList())
    val blockedDevices = _blockedDevices.asStateFlow()

    private val _roomError = MutableStateFlow<String?>(null)
    val roomError = _roomError.asStateFlow()

    private val _soundLevel = MutableStateFlow(0f)
    val soundLevel = _soundLevel.asStateFlow()

    private val _motionLevel = MutableStateFlow(0)
    val motionLevel = _motionLevel.asStateFlow()

    private val _powerPreset = MutableStateFlow(CameraPowerPreset.NORMAL)
    val powerPreset = _powerPreset.asStateFlow()

    private val _activeVideoQuality = MutableStateFlow(VideoQualityPreset.AUTO)
    val activeVideoQuality = _activeVideoQuality.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        store = SecureDeviceStore(this)
        db = SleepDatabase.getInstance(this)
        signalingClient = SignalingClient(lifecycleScope)
        webRtcManager = WebRtcManager(this, lifecycleScope, signalingClient, role = DeviceRole.CAMERA)
        lullabyPlayer = LullabyPlayer(lifecycleScope)

        soundDetector = AudioSoundDetector(
            onResult = { _soundLevel.value = it.levelNormalized },
            onAlertTriggered = { crying, level ->
                soundAlertsCount++
                signalingClient.send(JSONObject().apply {
                    put("type", "alert")
                    put("alertKind", if (crying) "CRY_DETECTED" else "SOUND")
                    put("levelPercent", level)
                    put("timestamp", System.currentTimeMillis())
                })
                logEvent(
                    eventType = "SOUND_ALERT",
                    title = if (crying) "Zvuk u sobi (moguć plač)" else "Zvuk iznad praga",
                    detail = "Nivo zvuka: $level%",
                    severity = "WARN"
                )
            }
        )

        motionDetector = MotionDetector(
            onMotionScore = { _motionLevel.value = it },
            onMotionAlert = { score ->
                motionAlertsCount++
                signalingClient.send(JSONObject().apply {
                    put("type", "alert")
                    put("alertKind", "MOTION")
                    put("levelPercent", score)
                    put("timestamp", System.currentTimeMillis())
                })
                logEvent(
                    eventType = "MOTION_ALERT",
                    title = "Pokret u bebinoj sobi",
                    detail = "Jačina pokreta: $score%",
                    severity = "INFO"
                )
            }
        )
        webRtcManager.frameProcessor = object : VideoFrameProcessor {
            override val shouldProcessI420: Boolean
                get() = nightVisionEnabled || motionDetector.enabled

            override fun processFrame(
                i420: VideoFrame.I420Buffer,
                rotation: Int,
                timestampNs: Long
            ): VideoFrame? {
                motionDetector.analyzeI420(i420)
                return if (nightVisionEnabled) {
                    NightVisionProcessor.enhanceI420Frame(i420, rotation, timestampNs)
                } else {
                    null
                }
            }
        }
        webRtcManager.iceServersProvider = { ensureFreshIceServers(forceRefresh = false) }

        lifecycleScope.launch {
            lullabyPlayer.state.collect { st ->
                soundDetector.updateExternalPlayback(st.isPlaying && !st.isPaused, st.volume)
            }
        }

        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "MakiBabySleep::CameraWakeLock"
        )

        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wifiManager.createWifiLock(
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            "MakiBabySleep::CameraWifiLock"
        ).apply { setReferenceCounted(false) }

        observeSignalingEvents()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val notification = buildNotification("Bebi kamera je aktivna i šifrovana")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                1001,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(1001, notification)
        }

        if (startedOnce) return START_STICKY
        startedOnce = true

        if (wakeLock?.isHeld == false) wakeLock?.acquire(12 * 60 * 60 * 1000L)
        if (wifiLock?.isHeld == false) runCatching { wifiLock?.acquire() }

        val settings = store.getSettings()
        val room = store.getOrCreateCameraRoom()
        _roomId.value = room.roomId
        _roomName.value = room.roomName

        val baseQuality = runCatching { VideoQualityPreset.valueOf(settings.defaultQuality) }
            .getOrDefault(VideoQualityPreset.AUTO)
        _activeVideoQuality.value = baseQuality

        webRtcManager.startLocalMedia(
            enableVideo = true,
            enableAudio = true,
            quality = baseQuality
        )
        runCatching { DeviceStandbyService.pauseCaptureForBabyCamera(this) }

        soundDetector.sensitivity = settings.soundSensitivity
        soundDetector.cooldownSeconds = settings.alertCooldownSeconds
        soundDetector.alertsEnabled = settings.soundAlertsEnabled
        soundDetector.cryHeuristicEnabled = settings.localCryDetectionEnabled
        soundDetector.start(lifecycleScope)

        motionDetector.enabled = settings.motionAlertsEnabled
        motionDetector.sensitivity = settings.motionSensitivity
        motionDetector.cooldownSeconds = settings.alertCooldownSeconds

        applyPowerPreset(settings.resolveCameraPreset(), persist = false)

        sessionStartMillis = System.currentTimeMillis()
        startBatteryPercent = EnvironmentSensors.getBatteryPercentage(this)

        lifecycleScope.launch {
            currentSessionId = db.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = sessionStartMillis,
                    endTimeMillis = null,
                    role = "CAMERA",
                    pairedDeviceName = room.roomName,
                    roomId = room.roomId,
                    startBatteryPercent = startBatteryPercent
                )
            )
            logEvent("SESSION_STARTED", "Kamera pokrenuta", "Soba ${room.roomName}", "INFO")

            val baseUrl = settings.resolveBackendBaseUrl()
            val remoteConfig = BackendConfigClient.fetchConfig(baseUrl)
            val effectiveWs = remoteConfig?.signalingWsUrl?.takeIf { it.isNotBlank() }
                ?: settings.effectiveSignalingUrl()
            val deviceId = store.getOrCreateDeviceId()
            val deviceSecret = store.getOrCreateDeviceSecret()

            ensureFreshIceServers(forceRefresh = true)

            signalingClient.connect(
                signalingUrl = effectiveWs,
                roomId = room.roomId,
                roomName = room.roomName,
                role = DeviceRole.CAMERA,
                peerId = store.getOrCreatePeerId(),
                deviceId = deviceId,
                deviceSecret = deviceSecret,
                isTv = false,
                deviceName = Build.MODEL,
                deviceType = "CAMERA_DEVICE"
            )
            BackendConfigClient.updateCentralStatus(
                baseUrl = baseUrl,
                deviceId = deviceId,
                deviceSecret = deviceSecret,
                appVersion = BuildConfig.VERSION_NAME,
                currentRole = DeviceRole.CAMERA.wireValue,
                micAvailable = true,
                cameraAvailable = true,
                standbyState = "ACTIVE_MONITORING",
                micActive = true,
                cameraActive = true,
                recoveryNeeded = false
            )
        }

        startTelemetryLoop()
        return START_STICKY
    }

    private suspend fun ensureFreshIceServers(forceRefresh: Boolean): List<PeerConnection.IceServer> =
        iceMutex.withLock {
            val existing = currentIceBundle
            val shouldFetch = forceRefresh || existing == null || existing.isExpired() || existing.needsRefresh()
            if (!shouldFetch && existing != null) {
                return@withLock existing.iceServers
            }
            val settings = store.getSettings()
            val bundle = BackendConfigClient.fetchEphemeralIceBundle(
                settings = settings,
                roomId = _roomId.value,
                roomName = _roomName.value,
                deviceId = store.getOrCreateDeviceId(),
                deviceSecret = store.getOrCreateDeviceSecret()
            )
            // Nikada ne zadrži istekle TURN kredencijale ako osvežavanje nije uspelo
            val chosen = if (bundle.fromBackend) {
                bundle
            } else if (existing != null && !existing.isExpired()) {
                existing
            } else {
                bundle
            }
            currentIceBundle = chosen
            Log.d(
                "MakiCamService",
                "ICE credentials ready (fromBackend=${chosen.fromBackend}, count=${chosen.iceServers.size}, ttl=${chosen.expiresInSec}s)"
            )
            chosen.iceServers
        }

    fun applyPowerPreset(preset: CameraPowerPreset, persist: Boolean = true) {
        val currentPreset = _powerPreset.value
        if (currentPreset == CameraPowerPreset.NORMAL && preset != CameraPowerPreset.NORMAL) {
            previousVideoPresetBeforeSaver = _activeVideoQuality.value
        }
        _powerPreset.value = preset

        if (persist) {
            val s = store.getSettings()
            store.saveSettings(s.copy(cameraPreset = preset.name))
        }

        when (preset) {
            CameraPowerPreset.NORMAL -> {
                val restored = previousVideoPresetBeforeSaver
                    ?: runCatching { VideoQualityPreset.valueOf(store.getSettings().defaultQuality) }
                        .getOrDefault(VideoQualityPreset.AUTO)
                previousVideoPresetBeforeSaver = null
                _activeVideoQuality.value = restored
                webRtcManager.updateVideoQuality(restored)
                motionDetector.analysisIntervalMs = 250L
            }
            CameraPowerPreset.BATTERY_SAVER -> {
                _activeVideoQuality.value = VideoQualityPreset.BATTERY_SAVER
                webRtcManager.updateVideoQuality(VideoQualityPreset.BATTERY_SAVER)
                motionDetector.analysisIntervalMs = 800L
            }
            CameraPowerPreset.WEAK_INTERNET -> {
                _activeVideoQuality.value = VideoQualityPreset.LOW
                webRtcManager.updateVideoQuality(VideoQualityPreset.LOW)
                motionDetector.analysisIntervalMs = 450L
            }
        }
    }

    fun setManualVideoQuality(preset: VideoQualityPreset) {
        _activeVideoQuality.value = preset
        previousVideoPresetBeforeSaver = preset
        if (_powerPreset.value != CameraPowerPreset.NORMAL) {
            _powerPreset.value = CameraPowerPreset.NORMAL
            val s = store.getSettings()
            store.saveSettings(s.copy(cameraPreset = CameraPowerPreset.NORMAL.name))
            motionDetector.analysisIntervalMs = 250L
        }
        webRtcManager.updateVideoQuality(preset)
    }

    fun renameRoom(newName: String) {
        _roomError.value = null
        signalingClient.send(
            JSONObject()
                .put("type", "rename-room")
                .put("newRoomName", newName.trim())
        )
    }

    fun approveViewer(targetDeviceId: String) {
        signalingClient.send(
            JSONObject()
                .put("type", "approve-viewer")
                .put("targetDeviceId", targetDeviceId)
        )
    }

    fun rejectViewer(targetDeviceId: String) {
        signalingClient.send(
            JSONObject()
                .put("type", "reject-viewer")
                .put("targetDeviceId", targetDeviceId)
        )
    }

    fun blockDevice(targetDeviceId: String) {
        signalingClient.send(
            JSONObject()
                .put("type", "block-device")
                .put("targetDeviceId", targetDeviceId)
        )
    }

    fun unblockDevice(targetDeviceId: String) {
        signalingClient.send(
            JSONObject()
                .put("type", "unblock-device")
                .put("targetDeviceId", targetDeviceId)
        )
    }

    fun revokeTrustedDevice(targetDeviceId: String) {
        signalingClient.send(
            JSONObject()
                .put("type", "revoke-device")
                .put("targetDeviceId", targetDeviceId)
        )
    }

    fun clearRoomError() {
        _roomError.value = null
    }

    private fun observeSignalingEvents() {
        lifecycleScope.launch {
            signalingClient.events.collect { msg ->
                val settings = store.getSettings()
                when (msg.optString("type")) {
                    "joined" -> {
                        val srvRoomId = msg.optString("roomId", _roomId.value)
                        val srvRoomName = msg.optString("roomName", _roomName.value)
                        if (srvRoomId.isNotBlank()) _roomId.value = srvRoomId
                        if (srvRoomName.isNotBlank()) {
                            _roomName.value = srvRoomName
                            store.renameCameraRoom(srvRoomName)
                            signalingClient.updateJoinRoomName(srvRoomId, srvRoomName)
                        }
                        val parents = msg.optJSONArray("parents")
                        val count = parents?.length() ?: 0
                        _connectedParentsCount.value = count
                        parseRoomDevices(msg)
                        val servers = ensureFreshIceServers(forceRefresh = false)
                        for (i in 0 until count) {
                            val parentId = parents!!.getJSONObject(i).getString("peerId")
                            webRtcManager.createPeerAndOffer(parentId, servers)
                        }
                    }
                    "room-devices" -> parseRoomDevices(msg)
                    "access-request" -> {
                        val reqObj = msg.optJSONObject("request") ?: return@collect
                        val req = PendingAccessRequest(
                            deviceId = reqObj.optString("deviceId"),
                            deviceName = reqObj.optString("deviceName", "Uređaj"),
                            deviceType = reqObj.optString("deviceType", "ANDROID_PHONE"),
                            role = reqObj.optString("role", "PARENT_MOBILE"),
                            requestedAtMillis = reqObj.optLong("requestedAt", System.currentTimeMillis())
                        )
                        if (req.deviceId.isNotBlank()) {
                            val updated = _pendingRequests.value.filterNot { it.deviceId == req.deviceId } + req
                            _pendingRequests.value = updated
                            if (settings.alertAccessRequests) {
                                NotificationHelper.postSmartAlert(
                                    context = this@BabyCameraForegroundService,
                                    settings = settings,
                                    sessionId = currentSessionId,
                                    roomId = _roomId.value,
                                    roomName = _roomName.value,
                                    eventType = "ACCESS_REQUEST",
                                    title = "Novi zahtev za gledanje",
                                    body = "${req.deviceName} želi da gleda sobu ${_roomName.value}.",
                                    severity = "CRITICAL",
                                    requiresAck = true,
                                    cooldownKey = "REQ_${req.deviceId}",
                                    cooldownMs = 8_000L
                                )
                            }
                        }
                    }
                    "room-renamed" -> {
                        val newName = msg.optString("roomName", "")
                        val rid = msg.optString("roomId", _roomId.value)
                        if (newName.isNotBlank()) {
                            _roomName.value = newName
                            store.renameCameraRoom(newName)
                            signalingClient.updateJoinRoomName(rid, newName)
                        }
                    }
                    "error" -> {
                        val errMsg = msg.optString("message", "")
                        if (errMsg.isNotBlank()) {
                            _roomError.value = errMsg
                        }
                    }
                    "signaling-lost" -> {
                        interruptionsCount++
                        logEvent("CONNECTION_LOST", "Prekid mreže na kameri", msg.optString("message", ""), "WARN")
                    }
                    "signaling-restored" -> {
                        restorationsCount++
                        logEvent("CONNECTION_RESTORED", "Veza kamere obnovljena", "Kamera je ponovo povezana", "INFO")
                    }
                    "parent-joined" -> {
                        val parentId = msg.getString("parentPeerId")
                        val devName = msg.optString("deviceName", "Roditeljski uređaj")
                        _connectedParentsCount.value = _connectedParentsCount.value + 1
                        val servers = ensureFreshIceServers(forceRefresh = false)
                        webRtcManager.createPeerAndOffer(parentId, servers)
                        if (settings.alertViewerConnected) {
                            NotificationHelper.postSmartAlert(
                                context = this@BabyCameraForegroundService,
                                settings = settings,
                                sessionId = currentSessionId,
                                roomId = _roomId.value,
                                roomName = _roomName.value,
                                eventType = "VIEWER_CONNECTED",
                                title = "Novi uređaj gleda sobu",
                                body = "$devName je započeo praćenje sobe ${_roomName.value}.",
                                severity = "INFO",
                                requiresAck = false,
                                cooldownKey = "JOIN_${msg.optString("deviceId", parentId)}",
                                cooldownMs = 15_000L
                            )
                        }
                    }
                    "parent-left" -> {
                        val parentId = msg.getString("parentPeerId")
                        val devId = msg.optString("deviceId", "")
                        val leftName = _connectedViewers.value.firstOrNull { it.deviceId == devId }?.deviceName ?: "Roditelj"
                        webRtcManager.removePeer(parentId)
                        _connectedParentsCount.value = (_connectedParentsCount.value - 1).coerceAtLeast(0)
                        if (settings.alertViewerLeft) {
                            NotificationHelper.postSmartAlert(
                                context = this@BabyCameraForegroundService,
                                settings = settings,
                                sessionId = currentSessionId,
                                roomId = _roomId.value,
                                roomName = _roomName.value,
                                eventType = "VIEWER_DISCONNECTED",
                                title = "Roditelj se odvezao",
                                body = "$leftName je napustio gledanje sobe ${_roomName.value}.",
                                severity = "INFO",
                                requiresAck = false,
                                cooldownKey = "LEFT_${devId.ifBlank { parentId }}",
                                cooldownMs = 15_000L
                            )
                        }
                    }
                    "request-offer" -> {
                        val parentId = msg.optString("fromPeerId")
                        if (parentId.isNotBlank()) {
                            val servers = ensureFreshIceServers(forceRefresh = false)
                            webRtcManager.createPeerAndOffer(parentId, servers)
                        }
                    }
                    "answer" -> {
                        webRtcManager.handleIncomingAnswer(msg.getString("fromPeerId"), msg.getJSONObject("sdp"))
                    }
                    "ice-candidate" -> {
                        webRtcManager.handleIncomingIce(msg.getString("fromPeerId"), msg.getJSONObject("candidate"))
                    }
                    "control" -> handleRemoteControl(msg)
                }
            }
        }
    }

    private fun handleRemoteControl(msg: JSONObject) {
        when (msg.optString("command")) {
            "QUALITY" -> {
                val preset = runCatching {
                    VideoQualityPreset.valueOf(msg.optString("value", "AUTO"))
                }.getOrDefault(VideoQualityPreset.AUTO)
                setManualVideoQuality(preset)
            }
            "SWITCH_CAMERA" -> webRtcManager.switchCamera()
            "MIC_MUTE" -> webRtcManager.setLocalAudioEnabled(!msg.optBoolean("muted", false))
            "NIGHT_MODE" -> nightVisionEnabled = msg.optBoolean("enabled", false)
            "REMOTE_MONITOR" -> {
                val cmd = msg.optString("value", "").trim().lowercase()
                val curAudio = webRtcManager.isLocalAudioActive.value
                val curVideo = webRtcManager.isLocalVideoActive.value
                when (cmd) {
                    "start-mic" -> lifecycleScope.launch {
                        webRtcManager.setDynamicCameraMedia(enableAudio = true, enableVideo = curVideo, quality = _activeVideoQuality.value)
                    }
                    "stop-mic" -> lifecycleScope.launch {
                        webRtcManager.setDynamicCameraMedia(enableAudio = false, enableVideo = curVideo, quality = _activeVideoQuality.value)
                    }
                    "start-camera" -> lifecycleScope.launch {
                        webRtcManager.setDynamicCameraMedia(enableAudio = curAudio, enableVideo = true, quality = _activeVideoQuality.value)
                    }
                    "stop-camera" -> lifecycleScope.launch {
                        webRtcManager.setDynamicCameraMedia(enableAudio = curAudio, enableVideo = false, quality = _activeVideoQuality.value)
                    }
                    "stop-monitoring" -> lifecycleScope.launch {
                        webRtcManager.setDynamicCameraMedia(enableAudio = false, enableVideo = false, quality = _activeVideoQuality.value)
                    }
                }
            }
            "POWER_PRESET" -> {
                val preset = runCatching {
                    CameraPowerPreset.valueOf(msg.optString("value", "NORMAL"))
                }.getOrDefault(CameraPowerPreset.NORMAL)
                applyPowerPreset(preset, persist = true)
            }
            "LULLABY" -> {
                val rawVal = msg.optString("value", "")
                val parsed = runCatching { JSONObject(rawVal) }.getOrNull() ?: msg.optJSONObject("payload")
                if (parsed != null) {
                    val action = parsed.optString("action", "PLAY")
                    val trackId = parsed.optString("trackId", lullabyPlayer.state.value.trackId)
                    val vol = if (parsed.has("volume")) (parsed.optInt("volume", 45) / 100f) else lullabyPlayer.state.value.volume
                    val timer = if (parsed.has("timerMinutes")) parsed.optInt("timerMinutes", 15) else lullabyPlayer.state.value.timerMinutes
                    when (action) {
                        "PLAY" -> lullabyPlayer.play(trackId, vol, timer)
                        "PAUSE" -> lullabyPlayer.pause()
                        "RESUME" -> lullabyPlayer.resume()
                        "STOP" -> lullabyPlayer.stop()
                        "VOLUME" -> lullabyPlayer.setVolume(vol)
                        "TIMER" -> lullabyPlayer.setTimerMinutes(timer)
                    }
                }
            }
        }
    }

    private fun parseRoomDevices(msg: JSONObject) {
        msg.optJSONArray("connectedViewers")?.let { arr ->
            val viewers = mutableListOf<RoomViewerDevice>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val connAt = if (obj.isNull("connectedAt")) null else obj.optLong("connectedAt")
                viewers.add(
                    RoomViewerDevice(
                        deviceId = obj.getString("deviceId"),
                        deviceName = obj.optString("deviceName", "Uređaj"),
                        deviceType = obj.optString("deviceType", "ANDROID_PHONE"),
                        role = obj.optString("role", "PARENT_MOBILE"),
                        online = obj.optBoolean("online", false),
                        watching = obj.optBoolean("watching", false),
                        connectedAtMillis = connAt,
                        lastSeenMillis = obj.optLong("lastSeen", System.currentTimeMillis())
                    )
                )
            }
            _connectedViewers.value = viewers
            _connectedParentsCount.value = viewers.count { it.online }
        }

        msg.optJSONArray("pendingRequests")?.let { arr ->
            val pending = mutableListOf<PendingAccessRequest>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                pending.add(
                    PendingAccessRequest(
                        deviceId = obj.getString("deviceId"),
                        deviceName = obj.optString("deviceName", "Uređaj"),
                        deviceType = obj.optString("deviceType", "ANDROID_PHONE"),
                        role = obj.optString("role", "PARENT_MOBILE"),
                        requestedAtMillis = obj.optLong("requestedAt", System.currentTimeMillis())
                    )
                )
            }
            _pendingRequests.value = pending
        }

        msg.optJSONArray("blockedDevices")?.let { arr ->
            val blocked = mutableListOf<BlockedRoomDevice>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                blocked.add(
                    BlockedRoomDevice(
                        deviceId = obj.getString("deviceId"),
                        deviceName = obj.optString("deviceName", "Blokirani uređaj"),
                        deviceType = obj.optString("deviceType", "ANDROID_PHONE"),
                        role = obj.optString("role", "PARENT_MOBILE"),
                        blockedAtMillis = obj.optLong("blockedAt", System.currentTimeMillis())
                    )
                )
            }
            _blockedDevices.value = blocked
        }
    }

    private fun startTelemetryLoop() {
        lifecycleScope.launch {
            while (isActive) {
                val settings = store.getSettings()
                val battery = EnvironmentSensors.getBatteryPercentage(this@BabyCameraForegroundService)
                val charging = EnvironmentSensors.isCharging(this@BabyCameraForegroundService)
                val powerSave = EnvironmentSensors.isPowerSaveMode(this@BabyCameraForegroundService)
                val batteryOpt = !EnvironmentSensors.isIgnoringBatteryOptimizations(this@BabyCameraForegroundService)
                val network = EnvironmentSensors.getCurrentNetworkType(this@BabyCameraForegroundService)
                val lullaby = lullabyPlayer.state.value

                if (battery in 1..settings.lowBatteryThreshold && !charging && !lowBatteryAlertSent) {
                    lowBatteryAlertSent = true
                    batteryWarningsCount++
                    if (settings.alertLowBattery) {
                        NotificationHelper.postSmartAlert(
                            context = this@BabyCameraForegroundService,
                            settings = settings,
                            sessionId = currentSessionId,
                            roomId = _roomId.value,
                            roomName = _roomName.value,
                            eventType = "BATTERY_LOW",
                            title = "Baterija ovog telefona je niska ($battery%)",
                            body = "Priključite kameru na punjač da ne bi došlo do prekida.",
                            severity = "CRITICAL",
                            requiresAck = true,
                            cooldownKey = "CAM_BAT_LOW",
                            cooldownMs = 180_000L
                        )
                    }
                } else if (battery > settings.lowBatteryThreshold + 5 || charging) {
                    lowBatteryAlertSent = false
                }

                if (currentIceBundle?.needsRefresh() == true) {
                    val refreshed = ensureFreshIceServers(forceRefresh = true)
                    webRtcManager.updateActiveIceServers(refreshed)
                }

                signalingClient.send(JSONObject().apply {
                    put("type", "telemetry")
                    put("batteryPercent", battery)
                    put("isCharging", charging)
                    put("isPowerSaveMode", powerSave)
                    put("batteryOptimized", batteryOpt)
                    put("batteryPreset", _powerPreset.value.name)
                    put("networkType", network.name)
                    put("soundLevel", _soundLevel.value.toDouble())
                    put("motionLevel", _motionLevel.value)
                    put("nightMode", nightVisionEnabled)
                    put("approvedViewersCount", _connectedViewers.value.size)
                    put("onlineViewersCount", _connectedViewers.value.count { it.online })
                    put("lullabyPlaying", lullaby.isPlaying && !lullaby.isPaused)
                    put("lullabyPaused", lullaby.isPaused)
                    put("lullabyVolume", (lullaby.volume * 100).toInt())
                    put("lullabyTrackId", lullaby.trackId)
                    put("lullabyTimerRemainingSec", lullaby.remainingSeconds)
                    put("micActive", webRtcManager.isLocalAudioActive.value)
                    put("cameraActive", webRtcManager.isLocalVideoActive.value)
                })
                delay(4000)
            }
        }
    }

    private fun logEvent(eventType: String, title: String, detail: String, severity: String) {
        val sid = currentSessionId ?: return
        lifecycleScope.launch {
            db.sleepEventDao().insert(
                SleepEventEntity(
                    sessionId = sid,
                    roomId = _roomId.value,
                    roomName = _roomName.value,
                    timestampMillis = System.currentTimeMillis(),
                    eventType = eventType,
                    title = title,
                    detail = detail,
                    severity = severity
                )
            )
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, MakiBabyApp.CHANNEL_CAMERA_SERVICE)
            .setContentTitle("MakiBaby Sleep — Bebina soba")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    private suspend fun finalizeActiveDbSession() {
        val sid = currentSessionId ?: return
        currentSessionId = null
        val endBattery = EnvironmentSensors.getBatteryPercentage(this)
        val existing = db.sleepSessionDao().getById(sid) ?: return
        if (existing.endTimeMillis == null) {
            db.sleepSessionDao().update(
                existing.copy(
                    endTimeMillis = System.currentTimeMillis(),
                    soundAlertsCount = soundAlertsCount,
                    motionAlertsCount = motionAlertsCount,
                    connectionInterruptions = interruptionsCount,
                    connectionRestorations = restorationsCount,
                    batteryWarningsCount = batteryWarningsCount,
                    endBatteryPercent = endBattery
                )
            )
        }
    }

    fun stopCameraCleanly() {
        lifecycleScope.launch {
            finalizeActiveDbSession()
            if (wifiLock?.isHeld == true) runCatching { wifiLock?.release() }
            if (wakeLock?.isHeld == true) runCatching { wakeLock?.release() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        val sid = currentSessionId
        if (sid != null) {
            currentSessionId = null
            val endBattery = EnvironmentSensors.getBatteryPercentage(this)
            CoroutineScope(Dispatchers.IO).launch {
                val existing = db.sleepSessionDao().getById(sid)
                if (existing != null && existing.endTimeMillis == null) {
                    db.sleepSessionDao().update(
                        existing.copy(
                            endTimeMillis = System.currentTimeMillis(),
                            soundAlertsCount = soundAlertsCount,
                            motionAlertsCount = motionAlertsCount,
                            connectionInterruptions = interruptionsCount,
                            connectionRestorations = restorationsCount,
                            batteryWarningsCount = batteryWarningsCount,
                            endBatteryPercent = endBattery
                        )
                    )
                }
            }
        }
        lullabyPlayer.stop()
        soundDetector.stop()
        signalingClient.disconnect()
        webRtcManager.release()
        if (wifiLock?.isHeld == true) runCatching { wifiLock?.release() }
        if (wakeLock?.isHeld == true) runCatching { wakeLock?.release() }
        runCatching { DeviceStandbyService.resumeAfterBabyCamera(this) }
        super.onDestroy()
    }
}
