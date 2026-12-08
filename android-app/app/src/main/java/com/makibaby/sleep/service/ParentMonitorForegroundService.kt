package com.makibaby.sleep.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.makibaby.sleep.MainActivity
import com.makibaby.sleep.MakiBabyApp
import com.makibaby.sleep.R
import com.makibaby.sleep.data.local.PairedDevice
import com.makibaby.sleep.data.local.SleepDatabase
import com.makibaby.sleep.data.local.SleepEventEntity
import com.makibaby.sleep.data.local.SleepSessionEntity
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.data.remote.EphemeralIceBundle
import com.makibaby.sleep.data.remote.RemoteBackendConfig
import com.makibaby.sleep.notification.NotificationHelper
import com.makibaby.sleep.signaling.SignalingClient
import com.makibaby.sleep.signaling.SignalingStatus
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.util.EnvironmentSensors
import com.makibaby.sleep.util.NetworkTransportType
import com.makibaby.sleep.webrtc.VideoQualityPreset
import com.makibaby.sleep.webrtc.WebRtcConnectionRoute
import com.makibaby.sleep.webrtc.WebRtcManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.webrtc.PeerConnection

data class ParentCameraTelemetry(
    val cameraOnline: Boolean = false,
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val isPowerSaveMode: Boolean = false,
    val batteryOptimized: Boolean = false,
    val batteryPreset: String = "NORMAL",
    val soundLevel: Float = 0f,
    val motionLevel: Int = 0,
    val nightMode: Boolean = false,
    val approvedViewersCount: Int = 0,
    val onlineViewersCount: Int = 0,
    val lullabyPlaying: Boolean = false,
    val lullabyPaused: Boolean = false,
    val lullabyVolume: Float = 0.45f,
    val lullabyTrackId: String = "lullaby_brahms",
    val lullabyTimerRemainingSec: Int = 0,
    val lastTelemetryAtMillis: Long = 0L
)

class ParentMonitorForegroundService : LifecycleService() {

    companion object {
        const val ACTION_START_MONITOR = "com.makibaby.sleep.action.START_PARENT_MONITOR"
        const val ACTION_STOP_MONITOR = "com.makibaby.sleep.action.STOP_PARENT_MONITOR"
        const val EXTRA_ROOM_ID = "extra_room_id"
        const val EXTRA_ROOM_NAME = "extra_room_name"
        const val EXTRA_DEVICE_NAME = "extra_device_name"
        private const val NOTIFICATION_ID = 1002

        fun startOrSwitchRoom(context: Context, device: PairedDevice) {
            val intent = Intent(context, ParentMonitorForegroundService::class.java).apply {
                action = ACTION_START_MONITOR
                putExtra(EXTRA_ROOM_ID, device.roomId)
                putExtra(EXTRA_ROOM_NAME, device.roomName)
                putExtra(EXTRA_DEVICE_NAME, device.deviceName)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopMonitoring(context: Context) {
            val intent = Intent(context, ParentMonitorForegroundService::class.java).apply {
                action = ACTION_STOP_MONITOR
            }
            context.startService(intent)
        }
    }

    inner class LocalBinder : Binder() {
        fun getService(): ParentMonitorForegroundService = this@ParentMonitorForegroundService
    }

    private val binder = LocalBinder()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null

    lateinit var store: SecureDeviceStore
    lateinit var db: SleepDatabase
    lateinit var signalingClient: SignalingClient
    lateinit var webRtcManager: WebRtcManager

    private var sessionJob: Job? = null
    private var signalingEventsJob: Job? = null
    private var statsObserverJob: Job? = null
    private var iceRefreshJob: Job? = null

    private val iceMutex = Mutex()
    private var currentIceBundle: EphemeralIceBundle? = null
    private var currentSessionId: Long? = null
    private var sessionStartMillis: Long = 0L
    private var soundAlertsCount = 0
    private var motionAlertsCount = 0
    private var connectionInterruptionsCount = 0
    private var connectionRestorationsCount = 0
    private var batteryWarningsCount = 0
    private var lowBatteryWarnedThisCycle = false
    private var wasDisconnectedPreviously = false

    private val _isMonitoring = MutableStateFlow(false)
    val isMonitoring = _isMonitoring.asStateFlow()

    private val _roomId = MutableStateFlow("")
    val roomId = _roomId.asStateFlow()

    private val _roomName = MutableStateFlow("")
    val roomName = _roomName.asStateFlow()

    private val _accessState = MutableStateFlow("connecting") // connecting | pending | approved | blocked | rejected | revoked | error
    val accessState = _accessState.asStateFlow()

    private val _accessMessage = MutableStateFlow<String?>(null)
    val accessMessage = _accessMessage.asStateFlow()

    private val _remoteConfig = MutableStateFlow<RemoteBackendConfig?>(null)
    val remoteConfig = _remoteConfig.asStateFlow()

    private val _telemetry = MutableStateFlow(ParentCameraTelemetry())
    val telemetry = _telemetry.asStateFlow()

    private val _lastConnectedAtMillis = MutableStateFlow<Long?>(null)
    val lastConnectedAtMillis = _lastConnectedAtMillis.asStateFlow()

    private val _audioRouteLabel = MutableStateFlow("Zvučnik")
    val audioRouteLabel = _audioRouteLabel.asStateFlow()

    private val _audioFocusInterrupted = MutableStateFlow(false)
    val audioFocusInterrupted = _audioFocusInterrupted.asStateFlow()

    private val _speakerMuted = MutableStateFlow(false)
    val speakerMuted = _speakerMuted.asStateFlow()

    private val _speakerVolume = MutableStateFlow(0.85f)
    val speakerVolume = _speakerVolume.asStateFlow()

    private val _selectedQuality = MutableStateFlow(VideoQualityPreset.AUTO)
    val selectedQuality = _selectedQuality.asStateFlow()

    private val _userRequestedSpeakerphone = MutableStateFlow(true)
    val userRequestedSpeakerphone = _userRequestedSpeakerphone.asStateFlow()

    private val _standbyOnline = MutableStateFlow(false)
    val standbyOnline = _standbyOnline.asStateFlow()

    private val _standbyState = MutableStateFlow("OFFLINE")
    val standbyState = _standbyState.asStateFlow()

    private val _remoteMicActive = MutableStateFlow(false)
    val remoteMicActive = _remoteMicActive.asStateFlow()

    private val _remoteCameraActive = MutableStateFlow(false)
    val remoteCameraActive = _remoteCameraActive.asStateFlow()

    private val _remoteCommandError = MutableStateFlow<String?>(null)
    val remoteCommandError = _remoteCommandError.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        store = SecureDeviceStore(this)
        db = SleepDatabase.getInstance(this)
        signalingClient = SignalingClient(lifecycleScope)
        webRtcManager = WebRtcManager(this, lifecycleScope, signalingClient, role = DeviceRole.PARENT_MOBILE)
        webRtcManager.iceServersProvider = { ensureFreshIceServers(forceRefresh = false) }
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "MakiBabySleep::ParentAudioWakeLock"
        )

        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wifiManager.createWifiLock(
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            "MakiBabySleep::ParentWifiLock"
        ).apply { setReferenceCounted(false) }

        registerAudioDeviceCallbacks()
        observeSignalingEvents()
        observeConnectionStatusUpdates()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val action = intent?.action

        if (action == ACTION_STOP_MONITOR) {
            stopMonitoringCleanly()
            return START_NOT_STICKY
        }

        val reqRoomId = intent?.getStringExtra(EXTRA_ROOM_ID)?.trim().orEmpty()
        val reqRoomName = intent?.getStringExtra(EXTRA_ROOM_NAME)?.trim().orEmpty()
        val reqDeviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME)?.trim().orEmpty()

        val targetDevice = resolveTargetDevice(reqRoomId, reqRoomName, reqDeviceName)
        if (targetDevice == null) {
            promoteToForeground("Nema aktivne sobe")
            stopSelf()
            return START_NOT_STICKY
        }

        promoteToForeground("Povezivanje sa ${targetDevice.roomName}...")

        // Single-session guard: ako je već aktivna ista soba, ne dupliraj sesiju niti audio stream
        val sameRoomAlreadyActive = _isMonitoring.value &&
            ((targetDevice.roomId.isNotBlank() && targetDevice.roomId == _roomId.value) ||
                targetDevice.roomName.equals(_roomName.value, ignoreCase = true))

        if (!sameRoomAlreadyActive) {
            startRoomSession(targetDevice)
        } else {
            signalingClient.triggerImmediateReconnect()
        }

        return START_STICKY
    }

    private fun resolveTargetDevice(reqRoomId: String, reqRoomName: String, reqDeviceName: String): PairedDevice? {
        if (reqRoomName.isNotBlank()) {
            return PairedDevice(
                roomId = reqRoomId,
                roomName = reqRoomName,
                deviceName = reqDeviceName.ifBlank { reqRoomName },
                role = "CAMERA",
                pairedAtMillis = System.currentTimeMillis()
            )
        }
        val lastName = store.getLastActiveRoomName()
        return store.getPairedDevices().firstOrNull {
            lastName != null && it.roomName.equals(lastName, ignoreCase = true)
        } ?: store.getPairedDevices().firstOrNull()
    }

    private fun promoteToForeground(statusText: String) {
        val notification = buildNotification(statusText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotificationText(statusText: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    private fun startRoomSession(device: PairedDevice) {
        sessionJob?.cancel()
        sessionJob = lifecycleScope.launch {
            // Zatvori prethodnu sesiju ako menjamo sobu (Room Switch)
            finalizeActiveDbSession()
            signalingClient.disconnect()
            webRtcManager.setParentTalkbackActive(false)
            webRtcManager.resetPeersForReconnect()
            iceMutex.withLock { currentIceBundle = null }
            NotificationHelper.clearSessionCooldowns()
            if (wakeLock?.isHeld == false) wakeLock?.acquire(12 * 60 * 60 * 1000L)
            if (wifiLock?.isHeld == false) runCatching { wifiLock?.acquire() }

            _isMonitoring.value = true
            _roomId.value = device.roomId
            _roomName.value = device.roomName
            _accessState.value = "connecting"
            _accessMessage.value = null
            _telemetry.value = ParentCameraTelemetry()
            _standbyOnline.value = false
            _standbyState.value = "OFFLINE"
            _remoteMicActive.value = false
            _remoteCameraActive.value = false
            _remoteCommandError.value = null
            soundAlertsCount = 0
            motionAlertsCount = 0
            connectionInterruptionsCount = 0
            connectionRestorationsCount = 0
            batteryWarningsCount = 0
            lowBatteryWarnedThisCycle = false
            wasDisconnectedPreviously = false

            store.setLastActiveRoom(device.roomId, device.roomName)
            requestMonitoringAudioFocus()
            configureAudioRouting()

            sessionStartMillis = System.currentTimeMillis()
            currentSessionId = db.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = sessionStartMillis,
                    endTimeMillis = null,
                    role = "PARENT",
                    pairedDeviceName = device.roomName,
                    roomId = device.roomId
                )
            )
            logEvent(
                eventType = "SESSION_STARTED",
                title = "Početak nadzora",
                detail = "Pokrenuto praćenje sobe ${device.roomName}",
                severity = "INFO"
            )

            val settings = store.getSettings()
            val baseUrl = settings.resolveBackendBaseUrl()
            val fetchedCfg = BackendConfigClient.fetchConfig(baseUrl)
            _remoteConfig.value = fetchedCfg
            val effectiveWs = fetchedCfg?.signalingWsUrl?.takeIf { it.isNotBlank() }
                ?: settings.effectiveSignalingUrl()

            // Roditeljski telefon NE otvara mikrofon pri startu sesije; mikrofon se otvara tek dok korisnik drži dugme "Govori bebi".
            webRtcManager.startLocalMedia(enableVideo = false, enableAudio = false)
            applyCurrentSpeakerVolume()
            startIceRefreshLoop()

            signalingClient.connect(
                signalingUrl = effectiveWs,
                roomId = device.roomId,
                roomName = device.roomName,
                role = DeviceRole.PARENT_MOBILE,
                peerId = store.getOrCreatePeerId(),
                deviceId = store.getOrCreateDeviceId(),
                deviceSecret = store.getOrCreateDeviceSecret(),
                isTv = false,
                deviceName = Build.MODEL,
                deviceType = "ANDROID_PHONE"
            )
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
            val bundle = BackendConfigClient.fetchEphemeralIceBundle(
                settings = settings,
                roomId = _roomId.value,
                roomName = _roomName.value,
                deviceId = store.getOrCreateDeviceId(),
                deviceSecret = store.getOrCreateDeviceSecret()
            )
            val chosen = if (bundle.fromBackend) {
                bundle
            } else if (existing != null && !existing.isExpired()) {
                existing
            } else {
                bundle
            }
            currentIceBundle = chosen
            Log.d(
                "MakiParentService",
                "ICE credentials ready (fromBackend=${chosen.fromBackend}, count=${chosen.iceServers.size}, ttl=${chosen.expiresInSec}s)"
            )
            chosen.iceServers
        }

    private fun startIceRefreshLoop() {
        iceRefreshJob?.cancel()
        iceRefreshJob = lifecycleScope.launch {
            while (isActive && _isMonitoring.value) {
                delay(180_000L)
                if (_accessState.value == "approved" && currentIceBundle?.needsRefresh() == true) {
                    val refreshed = ensureFreshIceServers(forceRefresh = true)
                    webRtcManager.updateActiveIceServers(refreshed)
                }
            }
        }
    }

    private fun observeSignalingEvents() {
        signalingEventsJob?.cancel()
        signalingEventsJob = lifecycleScope.launch {
            signalingClient.events.collect { msg ->
                val settings = store.getSettings()
                val rid = _roomId.value
                val rname = _roomName.value
                when (msg.optString("type")) {
                    "access-pending" -> {
                        _accessState.value = "pending"
                        _accessMessage.value = msg.optString("message", "Čeka se odobrenje vlasnika sobe...")
                        updateNotificationText("Čeka se odobrenje za $rname")
                    }
                    "joined", "access-approved" -> {
                        _accessState.value = "approved"
                        _accessMessage.value = null
                        val now = System.currentTimeMillis()
                        _lastConnectedAtMillis.value = now

                        val srvRoomId = msg.optString("roomId", rid)
                        val srvRoomName = msg.optString("roomName", rname)
                        if (srvRoomId.isNotBlank()) _roomId.value = srvRoomId
                        if (srvRoomName.isNotBlank()) {
                            _roomName.value = srvRoomName
                            store.savePairedDevice(
                                PairedDevice(
                                    roomId = srvRoomId,
                                    roomName = srvRoomName,
                                    deviceName = srvRoomName,
                                    role = "CAMERA",
                                    pairedAtMillis = System.currentTimeMillis()
                                )
                            )
                            signalingClient.updateJoinRoomName(srvRoomId, srvRoomName)
                        }
                        val camOnline = msg.optBoolean("cameraOnline", false)
                        val standbyOn = msg.optBoolean("standbyOnline", false)
                        val standbySt = msg.optString("standbyState", if (standbyOn) "STANDBY" else "OFFLINE")
                        val remMic = msg.optBoolean("micActive", camOnline)
                        val remCam = msg.optBoolean("cameraActive", camOnline)
                        _telemetry.value = _telemetry.value.copy(cameraOnline = camOnline)
                        _standbyOnline.value = standbyOn
                        _standbyState.value = standbySt
                        _remoteMicActive.value = remMic
                        _remoteCameraActive.value = remCam
                        _remoteCommandError.value = null
                        updateNotificationText(
                            when {
                                camOnline -> "Slušanje aktivno · $srvRoomName"
                                standbyOn -> "Pripravnost aktivna · $srvRoomName"
                                else -> "Povezano · čeka se uređaj u $srvRoomName"
                            }
                        )

                        ensureFreshIceServers(forceRefresh = false)
                        if (camOnline || remMic || remCam) {
                            signalingClient.send(JSONObject().put("type", "request-offer"))
                        }
                    }
                    "room-renamed" -> {
                        val newName = msg.optString("roomName", "")
                        val newRid = msg.optString("roomId", rid)
                        if (newName.isNotBlank()) {
                            _roomName.value = newName
                            _roomId.value = newRid
                            store.updatePairedRoomName(newRid, newName)
                            signalingClient.updateJoinRoomName(newRid, newName)
                            updateNotificationText("Slušanje aktivno · $newName")
                        }
                    }
                    "device-revoked" -> {
                        _accessState.value = "revoked"
                        _accessMessage.value = msg.optString("message", "Vlasnik sobe je uklonio pristup ovom uređaju.")
                        store.removePairedDevice(rname)
                        logEvent("ACCESS_REVOKED", "Pristup uklonjen", _accessMessage.value ?: "", "CRITICAL")
                    }
                    "device-blocked" -> {
                        _accessState.value = "blocked"
                        _accessMessage.value = msg.optString("message", "Ovaj uređaj je blokiran od strane vlasnika sobe.")
                        store.removePairedDevice(rname)
                        logEvent("DEVICE_BLOCKED", "Uređaj blokiran", _accessMessage.value ?: "", "CRITICAL")
                    }
                    "access-rejected" -> {
                        _accessState.value = "rejected"
                        _accessMessage.value = msg.optString("message", "Vlasnik sobe je odbio zahtev za pristup.")
                        store.removePairedDevice(rname)
                    }
                    "error" -> {
                        val code = msg.optString("code", "")
                        if (code == "ROOM_NOT_FOUND" || code == "DEVICE_BLOCKED") {
                            _accessState.value = "error"
                            _accessMessage.value = msg.optString("message", "Soba nije pronađena.")
                        }
                    }
                    "standby-status" -> {
                        val sOnline = msg.optBoolean("standbyOnline", false)
                        val sState = msg.optString("standbyState", if (sOnline) "STANDBY" else "OFFLINE")
                        val rMic = msg.optBoolean("micActive", false)
                        val rCam = msg.optBoolean("cameraActive", false)
                        _standbyOnline.value = sOnline
                        _standbyState.value = sState
                        _remoteMicActive.value = rMic
                        _remoteCameraActive.value = rCam
                        msg.optString("lastError", "").takeIf { it.isNotBlank() && it != "null" }?.let {
                            _remoteCommandError.value = it
                        } ?: run {
                            if (rMic || rCam || sState == "STANDBY") _remoteCommandError.value = null
                        }
                        if (!rMic && !rCam && !_telemetry.value.cameraOnline) {
                            webRtcManager.resetPeersForReconnect()
                        }
                        if (_accessState.value == "approved") {
                            updateNotificationText(
                                when {
                                    rMic || rCam -> "Daljinski nadzor aktivan · $rname"
                                    sOnline -> "Pripravnost aktivna · $rname"
                                    else -> "Kamera u sobi $rname nije dostupna"
                                }
                            )
                        }
                    }
                    "central-command-error" -> {
                        val errMsg = msg.optString("message", "Komanda za daljinski nadzor nije uspela.")
                        _remoteCommandError.value = errMsg
                    }
                    "camera-offline" -> {
                        _telemetry.value = _telemetry.value.copy(cameraOnline = false)
                        if (!_remoteMicActive.value && !_remoteCameraActive.value) {
                            webRtcManager.resetPeersForReconnect()
                        }
                        connectionInterruptionsCount++
                        wasDisconnectedPreviously = true
                        updateNotificationText(
                            if (_standbyOnline.value) "Pripravnost aktivna · $rname"
                            else "Kamera u sobi $rname nije dostupna"
                        )
                        if (!_standbyOnline.value && settings.alertCameraDisconnected) {
                            NotificationHelper.postSmartAlert(
                                context = this@ParentMonitorForegroundService,
                                settings = settings,
                                sessionId = currentSessionId,
                                roomId = rid,
                                roomName = rname,
                                eventType = "CAMERA_OFFLINE",
                                title = "Kamera nije dostupna",
                                body = "Telefon u sobi $rname je prekinuo vezu.",
                                severity = "CRITICAL",
                                requiresAck = true,
                                cooldownKey = "CAMERA_OFFLINE_$rid",
                                cooldownMs = 15_000L
                            )
                        } else {
                            logEvent("CAMERA_OFFLINE", "Kamera nije dostupna", "Telefon u sobi je zatvorio aktivnu kameru.", "WARN")
                        }
                    }
                    "camera-online" -> {
                        _telemetry.value = _telemetry.value.copy(cameraOnline = true)
                        _remoteMicActive.value = true
                        _remoteCameraActive.value = true
                        _remoteCommandError.value = null
                        _lastConnectedAtMillis.value = System.currentTimeMillis()
                        if (wasDisconnectedPreviously) {
                            wasDisconnectedPreviously = false
                            connectionRestorationsCount++
                            if (settings.alertConnectionRestored) {
                                NotificationHelper.postSmartAlert(
                                    context = this@ParentMonitorForegroundService,
                                    settings = settings,
                                    sessionId = currentSessionId,
                                    roomId = rid,
                                    roomName = rname,
                                    eventType = "CONNECTION_RESTORED",
                                    title = "Veza je ponovo uspostavljena",
                                    body = "Kamera u sobi $rname je ponovo na mreži.",
                                    severity = "INFO",
                                    requiresAck = false,
                                    cooldownKey = "RESTORED_$rid",
                                    cooldownMs = 10_000L
                                )
                            }
                        }
                        if (_accessState.value == "approved") {
                            updateNotificationText("Slušanje aktivno · $rname")
                            signalingClient.send(JSONObject().put("type", "request-offer"))
                        }
                    }
                    "signaling-lost" -> {
                        connectionInterruptionsCount++
                        wasDisconnectedPreviously = true
                        val srvDown = msg.optBoolean("serverUnavailable", false)
                        updateNotificationText(if (srvDown) "Server se pokreće · $rname" else "Veza prekinuta · $rname")
                        if (settings.alertCameraDisconnected) {
                            NotificationHelper.postSmartAlert(
                                context = this@ParentMonitorForegroundService,
                                settings = settings,
                                sessionId = currentSessionId,
                                roomId = rid,
                                roomName = rname,
                                eventType = "CONNECTION_LOST",
                                title = if (srvDown) "Server je privremeno nedostupan" else "Veza sa sobom je prekinuta",
                                body = msg.optString("message", "Proverite internet na telefonu."),
                                severity = "CRITICAL",
                                requiresAck = true,
                                cooldownKey = "SIG_LOST_$rid",
                                cooldownMs = 30_000L
                            )
                        }
                    }
                    "signaling-restored" -> {
                        if (wasDisconnectedPreviously) {
                            wasDisconnectedPreviously = false
                            connectionRestorationsCount++
                            if (settings.alertConnectionRestored) {
                                NotificationHelper.postSmartAlert(
                                    context = this@ParentMonitorForegroundService,
                                    settings = settings,
                                    sessionId = currentSessionId,
                                    roomId = rid,
                                    roomName = rname,
                                    eventType = "CONNECTION_RESTORED",
                                    title = "Veza ponovo uspostavljena",
                                    body = "Praćenje sobe $rname je nastavljeno.",
                                    severity = "INFO",
                                    requiresAck = false,
                                    cooldownKey = "SIG_RESTORED_$rid",
                                    cooldownMs = 10_000L
                                )
                            }
                        }
                    }
                    "offer" -> {
                        if (_accessState.value == "approved") {
                            val servers = ensureFreshIceServers(forceRefresh = false)
                            webRtcManager.handleIncomingOffer(
                                msg.getString("fromPeerId"),
                                msg.getJSONObject("sdp"),
                                servers
                            )
                            _lastConnectedAtMillis.value = System.currentTimeMillis()
                            applyCurrentSpeakerVolume()
                        }
                    }
                    "ice-candidate" -> {
                        webRtcManager.handleIncomingIce(
                            msg.getString("fromPeerId"),
                            msg.getJSONObject("candidate")
                        )
                    }
                    "telemetry" -> {
                        val bat = msg.optInt("batteryPercent", -1)
                        val charging = msg.optBoolean("isCharging", false)
                        val updated = ParentCameraTelemetry(
                            cameraOnline = true,
                            batteryPercent = bat,
                            isCharging = charging,
                            isPowerSaveMode = msg.optBoolean("isPowerSaveMode", false),
                            batteryOptimized = msg.optBoolean("batteryOptimized", false),
                            batteryPreset = msg.optString("batteryPreset", "NORMAL"),
                            soundLevel = msg.optDouble("soundLevel", 0.0).toFloat(),
                            motionLevel = msg.optInt("motionLevel", 0),
                            nightMode = msg.optBoolean("nightMode", _telemetry.value.nightMode),
                            approvedViewersCount = msg.optInt("approvedViewersCount", 0),
                            onlineViewersCount = msg.optInt("onlineViewersCount", 0),
                            lullabyPlaying = msg.optBoolean("lullabyPlaying", false),
                            lullabyPaused = msg.optBoolean("lullabyPaused", false),
                            lullabyVolume = (msg.optInt("lullabyVolume", 45).coerceIn(0, 100) / 100f),
                            lullabyTrackId = msg.optString("lullabyTrackId", "lullaby_brahms"),
                            lullabyTimerRemainingSec = msg.optInt("lullabyTimerRemainingSec", 0),
                            lastTelemetryAtMillis = System.currentTimeMillis()
                        )
                        _telemetry.value = updated
                        if (msg.has("micActive")) {
                            _remoteMicActive.value = msg.optBoolean("micActive", true)
                        }
                        if (msg.has("cameraActive")) {
                            _remoteCameraActive.value = msg.optBoolean("cameraActive", true)
                        }

                        if (bat in 1..settings.lowBatteryThreshold && !charging && !lowBatteryWarnedThisCycle) {
                            lowBatteryWarnedThisCycle = true
                            batteryWarningsCount++
                            if (settings.alertLowBattery) {
                                NotificationHelper.postSmartAlert(
                                    context = this@ParentMonitorForegroundService,
                                    settings = settings,
                                    sessionId = currentSessionId,
                                    roomId = rid,
                                    roomName = rname,
                                    eventType = "BATTERY_LOW",
                                    title = "Baterija kamere je pri kraju ($bat%)",
                                    body = "Povežite telefon u sobi $rname na punjač.",
                                    severity = "CRITICAL",
                                    requiresAck = true,
                                    cooldownKey = "BAT_LOW_$rid",
                                    cooldownMs = 180_000L
                                )
                            }
                        } else if (bat > settings.lowBatteryThreshold + 5 || charging) {
                            lowBatteryWarnedThisCycle = false
                        }
                    }
                    "alert" -> {
                        val kind = msg.optString("alertKind", "SOUND")
                        val level = msg.optInt("levelPercent", 0)
                        if (kind == "MOTION") {
                            motionAlertsCount++
                            if (settings.motionAlertsEnabled) {
                                NotificationHelper.postSmartAlert(
                                    context = this@ParentMonitorForegroundService,
                                    settings = settings,
                                    sessionId = currentSessionId,
                                    roomId = rid,
                                    roomName = rname,
                                    eventType = "MOTION_ALERT",
                                    title = "Pokret u bebinoj sobi",
                                    body = "Zabeležen je pokret u sobi $rname ($level%).",
                                    severity = "WARN",
                                    requiresAck = false,
                                    cooldownKey = "MOTION_$rid"
                                )
                            }
                        } else {
                            soundAlertsCount++
                            if (settings.soundAlertsEnabled) {
                                val title = "Jači zvuk u bebinoj sobi"
                                val body = if (kind == "CRY_DETECTED") {
                                    "Detektovan je povišen nivo zvuka (moguć plač, $level%) u sobi $rname."
                                } else {
                                    "Zabeležen je zvuk iznad praga osetljivosti ($level%) u sobi $rname."
                                }
                                NotificationHelper.postSmartAlert(
                                    context = this@ParentMonitorForegroundService,
                                    settings = settings,
                                    sessionId = currentSessionId,
                                    roomId = rid,
                                    roomName = rname,
                                    eventType = "SOUND_ALERT",
                                    title = title,
                                    body = body,
                                    severity = "CRITICAL",
                                    requiresAck = true,
                                    cooldownKey = "SOUND_$rid"
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun observeConnectionStatusUpdates() {
        statsObserverJob?.cancel()
        statsObserverJob = lifecycleScope.launch {
            webRtcManager.stats.collect { snap ->
                if (snap.route == WebRtcConnectionRoute.DIRECT_P2P || snap.route == WebRtcConnectionRoute.TURN_RELAY) {
                    _lastConnectedAtMillis.value = System.currentTimeMillis()
                    if (_isMonitoring.value && _roomName.value.isNotBlank()) {
                        updateNotificationText("Povezano · ${_roomName.value}")
                    }
                }
            }
        }
    }

    fun setSpeakerMuted(muted: Boolean) {
        _speakerMuted.value = muted
        applyCurrentSpeakerVolume()
        configureAudioRouting()
    }

    fun setSpeakerVolume(volume: Float) {
        val safe = volume.coerceIn(0f, 1f)
        _speakerMuted.value = false
        _speakerVolume.value = safe
        applyCurrentSpeakerVolume()
    }

    fun toggleSpeakerphone() {
        _userRequestedSpeakerphone.value = !_userRequestedSpeakerphone.value
        configureAudioRouting()
    }

    fun setTalkToBaby(active: Boolean) {
        if (_accessState.value == "approved") {
            webRtcManager.setParentTalkbackActive(active)
        } else if (!active) {
            webRtcManager.setParentTalkbackActive(false)
        }
    }

    fun sendNightMode(enabled: Boolean) {
        if (_accessState.value != "approved") return
        _telemetry.value = _telemetry.value.copy(nightMode = enabled)
        signalingClient.send(JSONObject().apply {
            put("type", "control")
            put("command", "NIGHT_MODE")
            put("enabled", enabled)
        })
    }

    fun sendVideoQuality(preset: VideoQualityPreset) {
        if (_accessState.value != "approved") return
        _selectedQuality.value = preset
        signalingClient.send(JSONObject().apply {
            put("type", "control")
            put("command", "QUALITY")
            put("value", preset.name)
        })
    }

    fun sendLullabyCommand(action: String, trackId: String? = null, volume: Float? = null, timerMinutes: Int? = null) {
        if (_accessState.value != "approved") return
        val cmdObj = JSONObject().apply {
            put("action", action)
            trackId?.let { put("trackId", it) }
            volume?.let { put("volume", (it.coerceIn(0f, 1f) * 100).toInt()) }
            timerMinutes?.let { put("timerMinutes", it) }
        }
        signalingClient.send(JSONObject().apply {
            put("type", "control")
            put("command", "LULLABY")
            put("value", cmdObj.toString())
        })
    }

    fun clearRemoteCommandError() {
        _remoteCommandError.value = null
    }

    fun sendRemoteMonitorCommand(command: String) {
        if (_accessState.value != "approved") return
        _remoteCommandError.value = null
        val normalized = command.trim().lowercase()
        val ok = signalingClient.send(JSONObject().apply {
            put("type", "control")
            put("command", "REMOTE_MONITOR")
            put("value", normalized)
        })
        if (!ok) {
            _remoteCommandError.value = "Veza sa serverom trenutno nije aktivna."
        } else if (normalized == "stop-monitoring") {
            webRtcManager.setParentTalkbackActive(false)
            if (!_telemetry.value.cameraOnline) {
                webRtcManager.resetPeersForReconnect()
            }
        }
    }

    fun reconnectNow() {
        if (!_isMonitoring.value) return
        val net = EnvironmentSensors.getCurrentNetworkType(this)
        if (net != NetworkTransportType.OFFLINE) {
            lifecycleScope.launch {
                val refreshed = ensureFreshIceServers(forceRefresh = true)
                webRtcManager.updateActiveIceServers(refreshed)
                signalingClient.triggerImmediateReconnect()
                if (_accessState.value == "approved" && _telemetry.value.cameraOnline) {
                    signalingClient.send(JSONObject().put("type", "request-offer"))
                }
            }
        }
    }

    fun restoreAudioFocus() {
        requestMonitoringAudioFocus()
        configureAudioRouting()
        applyCurrentSpeakerVolume()
        _audioFocusInterrupted.value = false
    }

    private fun applyCurrentSpeakerVolume() {
        val vol = if (_speakerMuted.value) 0f else _speakerVolume.value
        webRtcManager.setRemoteAudioVolume(vol)
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                _audioFocusInterrupted.value = false
                applyCurrentSpeakerVolume()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                val ducked = if (_speakerMuted.value) 0f else (_speakerVolume.value * 0.25f)
                webRtcManager.setRemoteAudioVolume(ducked)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                webRtcManager.setRemoteAudioVolume(0f)
                _audioFocusInterrupted.value = true
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                webRtcManager.setRemoteAudioVolume(0f)
                _audioFocusInterrupted.value = true
                val settings = store.getSettings()
                if (settings.alertAudioInterrupted) {
                    NotificationHelper.postSmartAlert(
                        context = this,
                        settings = settings,
                        sessionId = currentSessionId,
                        roomId = _roomId.value,
                        roomName = _roomName.value,
                        eventType = "AUDIO_INTERRUPTED",
                        title = "Pozadinski zvuk je prekinut",
                        body = "Druga aplikacija ili poziv je preuzeo zvuk. Dodirnite za povratak nadzora.",
                        severity = "CRITICAL",
                        requiresAck = true,
                        cooldownKey = "AUDIO_LOSS",
                        cooldownMs = 15_000L
                    )
                }
            }
        }
    }

    private fun requestMonitoringAudioFocus() {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .setWillPauseWhenDucked(false)
            .build()
        audioFocusRequest = req
        val res = audioManager.requestAudioFocus(req)
        _audioFocusInterrupted.value = (res != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    private fun registerAudioDeviceCallbacks() {
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                configureAudioRouting()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                configureAudioRouting()
            }
        }
        audioDeviceCallback = cb
        audioManager.registerAudioDeviceCallback(cb, null)
    }

    private fun configureAudioRouting() {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val hasBluetooth = outputs.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        val hasWired = outputs.any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }

        var bluetoothRouted = false
        var wiredRouted = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val commDevices = audioManager.availableCommunicationDevices
            val btCommDevice = if (hasBluetooth) {
                commDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                }
            } else null

            val wiredCommDevice = if (btCommDevice == null && hasWired) {
                commDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
            } else null

            val target = btCommDevice
                ?: wiredCommDevice
                ?: if (!hasBluetooth && _userRequestedSpeakerphone.value) {
                    commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                } else if (!hasBluetooth) {
                    commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                } else {
                    null
                }

            val applied = if (target != null) {
                runCatching { audioManager.setCommunicationDevice(target) }.getOrDefault(false)
            } else {
                false
            }

            if (applied && btCommDevice != null && target == btCommDevice) {
                bluetoothRouted = true
            } else if (applied && wiredCommDevice != null && target == wiredCommDevice) {
                wiredRouted = true
            } else if (hasBluetooth) {
                // A2DP-only Bluetooth slušaoci bez SCO komunikacionog uređaja: ukloni speakerphone forsiranjem
                @Suppress("DEPRECATION")
                if (audioManager.isBluetoothA2dpOn || audioManager.isBluetoothScoOn) {
                    bluetoothRouted = true
                }
            }
        } else {
            @Suppress("DEPRECATION")
            when {
                hasBluetooth -> {
                    audioManager.isSpeakerphoneOn = false
                    audioManager.isBluetoothScoOn = true
                    runCatching { audioManager.startBluetoothSco() }
                    bluetoothRouted = true
                }
                hasWired -> {
                    audioManager.isSpeakerphoneOn = false
                    @Suppress("DEPRECATION")
                    if (audioManager.isBluetoothScoOn) {
                        audioManager.stopBluetoothSco()
                        audioManager.isBluetoothScoOn = false
                    }
                    wiredRouted = true
                }
                else -> {
                    @Suppress("DEPRECATION")
                    if (audioManager.isBluetoothScoOn) {
                        audioManager.stopBluetoothSco()
                        audioManager.isBluetoothScoOn = false
                    }
                    audioManager.isSpeakerphoneOn = _userRequestedSpeakerphone.value
                }
            }
        }

        _audioRouteLabel.value = when {
            bluetoothRouted -> "Bluetooth"
            wiredRouted || hasWired -> "Slušalice"
            _userRequestedSpeakerphone.value -> "Zvučnik"
            else -> "Slušalica"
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

    private suspend fun finalizeActiveDbSession() {
        val sid = currentSessionId ?: return
        currentSessionId = null
        val existing = db.sleepSessionDao().getById(sid) ?: return
        db.sleepSessionDao().update(
            existing.copy(
                endTimeMillis = System.currentTimeMillis(),
                pairedDeviceName = _roomName.value.ifBlank { existing.pairedDeviceName },
                soundAlertsCount = soundAlertsCount,
                motionAlertsCount = motionAlertsCount,
                connectionInterruptions = connectionInterruptionsCount,
                connectionRestorations = connectionRestorationsCount,
                batteryWarningsCount = batteryWarningsCount,
                endBatteryPercent = _telemetry.value.batteryPercent
            )
        )
    }

    fun stopMonitoringCleanly() {
        _isMonitoring.value = false
        iceRefreshJob?.cancel()
        webRtcManager.setParentTalkbackActive(false)
        if (!_telemetry.value.cameraOnline && (_remoteMicActive.value || _remoteCameraActive.value)) {
            signalingClient.send(JSONObject().apply {
                put("type", "control")
                put("command", "REMOTE_MONITOR")
                put("value", "stop-monitoring")
            })
        }
        lifecycleScope.launch {
            finalizeActiveDbSession()
            NotificationHelper.acknowledgeAll(this@ParentMonitorForegroundService)
            if (wifiLock?.isHeld == true) runCatching { wifiLock?.release() }
            if (wakeLock?.isHeld == true) runCatching { wakeLock?.release() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ParentMonitorForegroundService::class.java).apply {
            action = ACTION_STOP_MONITOR
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, MakiBabyApp.CHANNEL_PARENT_SERVICE)
            .setContentTitle("MakiBaby Sleep — Nadzor bebe")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, "Otvori", openPending)
            .addAction(0, "Zaustavi", stopPending)
            .build()
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onDestroy() {
        _isMonitoring.value = false
        sessionJob?.cancel()
        signalingEventsJob?.cancel()
        statsObserverJob?.cancel()
        iceRefreshJob?.cancel()

        val sid = currentSessionId
        if (sid != null) {
            currentSessionId = null
            // Best-effort non-blocking cleanup if destroyed externally
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                val existing = db.sleepSessionDao().getById(sid)
                if (existing != null && existing.endTimeMillis == null) {
                    db.sleepSessionDao().update(
                        existing.copy(
                            endTimeMillis = System.currentTimeMillis(),
                            soundAlertsCount = soundAlertsCount,
                            motionAlertsCount = motionAlertsCount,
                            connectionInterruptions = connectionInterruptionsCount,
                            connectionRestorations = connectionRestorationsCount,
                            batteryWarningsCount = batteryWarningsCount
                        )
                    )
                }
            }
        }

        audioDeviceCallback?.let { runCatching { audioManager.unregisterAudioDeviceCallback(it) } }
        audioFocusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        } else {
            @Suppress("DEPRECATION")
            if (audioManager.isBluetoothScoOn) {
                runCatching { audioManager.stopBluetoothSco() }
                audioManager.isBluetoothScoOn = false
            }
        }
        audioManager.mode = AudioManager.MODE_NORMAL

        signalingClient.disconnect()
        webRtcManager.release()
        if (wifiLock?.isHeld == true) runCatching { wifiLock?.release() }
        if (wakeLock?.isHeld == true) runCatching { wakeLock?.release() }
        super.onDestroy()
    }
}
