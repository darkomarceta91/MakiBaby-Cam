package com.makibaby.sleep.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.makibaby.sleep.MainActivity
import com.makibaby.sleep.MakiBabyApp
import com.makibaby.sleep.R
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.data.local.TrustedRoomDevice
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.detection.AudioSoundDetector
import com.makibaby.sleep.detection.MotionDetector
import com.makibaby.sleep.signaling.SignalingClient
import com.makibaby.sleep.util.DeviceRole
import com.makibaby.sleep.util.EnvironmentSensors
import com.makibaby.sleep.webrtc.VideoQualityPreset
import com.makibaby.sleep.webrtc.WebRtcManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.PeerConnection

class BabyCameraForegroundService : LifecycleService() {

    inner class LocalBinder : Binder() {
        fun getService(): BabyCameraForegroundService = this@BabyCameraForegroundService
    }

    private val binder = LocalBinder()
    private var wakeLock: PowerManager.WakeLock? = null
    private var cachedIceServers: List<PeerConnection.IceServer> = emptyList()

    lateinit var store: SecureDeviceStore
    lateinit var signalingClient: SignalingClient
    lateinit var webRtcManager: WebRtcManager
    lateinit var soundDetector: AudioSoundDetector
    lateinit var motionDetector: MotionDetector

    private val _connectedParentsCount = MutableStateFlow(0)
    val connectedParentsCount = _connectedParentsCount.asStateFlow()

    private val _trustedDevices = MutableStateFlow<List<TrustedRoomDevice>>(emptyList())
    val trustedDevices = _trustedDevices.asStateFlow()

    private val _soundLevel = MutableStateFlow(0f)
    val soundLevel = _soundLevel.asStateFlow()

    private val _motionLevel = MutableStateFlow(0)
    val motionLevel = _motionLevel.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        store = SecureDeviceStore(this)
        signalingClient = SignalingClient(lifecycleScope)
        webRtcManager = WebRtcManager(this, lifecycleScope, signalingClient, role = DeviceRole.CAMERA)

        soundDetector = AudioSoundDetector(
            onResult = { _soundLevel.value = it.levelNormalized },
            onAlertTriggered = { crying, level ->
                signalingClient.send(JSONObject().apply {
                    put("type", "alert")
                    put("alertKind", if (crying) "CRY_DETECTED" else "SOUND")
                    put("levelPercent", level)
                    put("timestamp", System.currentTimeMillis())
                })
            }
        )

        motionDetector = MotionDetector(
            onMotionScore = { _motionLevel.value = it },
            onMotionAlert = { score ->
                signalingClient.send(JSONObject().apply {
                    put("type", "alert")
                    put("alertKind", "MOTION")
                    put("levelPercent", score)
                    put("timestamp", System.currentTimeMillis())
                })
            }
        )
        webRtcManager.motionDetector = motionDetector

        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "MakiBabySleep::CameraWakeLock"
        ).apply { acquire(12 * 60 * 60 * 1000L) }

        observeSignalingEvents()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val notification = buildNotification("Bebi kamera je aktivna i šifrovana")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                1001,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(1001, notification)
        }

        val settings = store.getSettings()
        val (roomCode, authToken) = store.getOrCreateCameraCredentials()
        val quality = runCatching { VideoQualityPreset.valueOf(settings.defaultQuality) }
            .getOrDefault(VideoQualityPreset.AUTO)

        webRtcManager.startLocalMedia(
            enableVideo = true,
            enableAudio = true,
            quality = quality
        )

        soundDetector.sensitivity = settings.soundSensitivity
        soundDetector.cooldownSeconds = settings.alertCooldownSeconds
        soundDetector.alertsEnabled = settings.soundAlertsEnabled
        soundDetector.cryHeuristicEnabled = settings.localCryDetectionEnabled
        soundDetector.start(lifecycleScope)

        motionDetector.enabled = settings.motionAlertsEnabled
        motionDetector.sensitivity = settings.motionSensitivity
        motionDetector.cooldownSeconds = settings.alertCooldownSeconds

        lifecycleScope.launch {
            val baseUrl = settings.resolveBackendBaseUrl()
            val remoteConfig = BackendConfigClient.fetchConfig(baseUrl)
            val effectiveWs = remoteConfig?.signalingWsUrl?.takeIf { it.isNotBlank() }
                ?: settings.effectiveSignalingUrl()
            val deviceId = store.getOrCreateDeviceId()
            val deviceSecret = store.getOrCreateDeviceSecret()

            cachedIceServers = BackendConfigClient.fetchEphemeralIceServers(
                settings = settings,
                roomCode = roomCode,
                authToken = authToken,
                deviceId = deviceId
            )

            signalingClient.connect(
                signalingUrl = effectiveWs,
                roomCode = roomCode,
                authToken = authToken,
                role = DeviceRole.CAMERA,
                peerId = store.getOrCreatePeerId(),
                deviceId = deviceId,
                deviceSecret = deviceSecret,
                isTv = false,
                deviceName = Build.MODEL
            )
        }

        startTelemetryLoop()
        return START_STICKY
    }

    fun revokeTrustedDevice(targetDeviceId: String) {
        signalingClient.send(
            JSONObject()
                .put("type", "revoke-device")
                .put("targetDeviceId", targetDeviceId)
        )
    }

    private fun observeSignalingEvents() {
        lifecycleScope.launch {
            signalingClient.events.collect { msg ->
                when (msg.optString("type")) {
                    "joined" -> {
                        val parents = msg.optJSONArray("parents")
                        val count = parents?.length() ?: 0
                        _connectedParentsCount.value = count
                        parseTrustedDevices(msg)
                        for (i in 0 until count) {
                            val parentId = parents!!.getJSONObject(i).getString("peerId")
                            webRtcManager.createPeerAndOffer(parentId, cachedIceServers)
                        }
                    }
                    "trusted-devices" -> parseTrustedDevices(msg)
                    "parent-joined" -> {
                        val parentId = msg.getString("parentPeerId")
                        _connectedParentsCount.value = _connectedParentsCount.value + 1
                        webRtcManager.createPeerAndOffer(parentId, cachedIceServers)
                    }
                    "parent-left" -> {
                        val parentId = msg.getString("parentPeerId")
                        webRtcManager.removePeer(parentId)
                        _connectedParentsCount.value = (_connectedParentsCount.value - 1).coerceAtLeast(0)
                    }
                    "request-offer" -> {
                        val parentId = msg.optString("fromPeerId")
                        if (parentId.isNotBlank()) {
                            webRtcManager.createPeerAndOffer(parentId, cachedIceServers)
                        }
                    }
                    "answer" -> {
                        webRtcManager.handleIncomingAnswer(msg.getString("fromPeerId"), msg.getJSONObject("sdp"))
                    }
                    "ice-candidate" -> {
                        webRtcManager.handleIncomingIce(msg.getString("fromPeerId"), msg.getJSONObject("candidate"))
                    }
                    "control" -> {
                        when (msg.optString("command")) {
                            "QUALITY" -> {
                                val preset = runCatching {
                                    VideoQualityPreset.valueOf(msg.optString("value", "AUTO"))
                                }.getOrDefault(VideoQualityPreset.AUTO)
                                webRtcManager.updateVideoQuality(preset)
                            }
                            "SWITCH_CAMERA" -> webRtcManager.switchCamera()
                            "MIC_MUTE" -> webRtcManager.setLocalAudioEnabled(!msg.optBoolean("muted", false))
                            "NIGHT_MODE" -> webRtcManager.nightVisionEnabled = msg.optBoolean("enabled", false)
                        }
                    }
                }
            }
        }
    }

    private fun parseTrustedDevices(msg: JSONObject) {
        val arr = msg.optJSONArray("devices") ?: msg.optJSONArray("trustedDevices") ?: return
        val list = mutableListOf<TrustedRoomDevice>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            list.add(
                TrustedRoomDevice(
                    deviceId = obj.getString("deviceId"),
                    deviceName = obj.optString("deviceName", "Uređaj"),
                    role = obj.optString("role", "PARENT_MOBILE"),
                    online = obj.optBoolean("online", false),
                    revoked = obj.optBoolean("revoked", false)
                )
            )
        }
        _trustedDevices.value = list
    }

    private fun startTelemetryLoop() {
        lifecycleScope.launch {
            while (isActive) {
                val battery = EnvironmentSensors.getBatteryPercentage(this@BabyCameraForegroundService)
                val network = EnvironmentSensors.getCurrentNetworkType(this@BabyCameraForegroundService)
                signalingClient.send(JSONObject().apply {
                    put("type", "telemetry")
                    put("batteryPercent", battery)
                    put("networkType", network.name)
                    put("soundLevel", _soundLevel.value.toDouble())
                    put("motionLevel", _motionLevel.value)
                    put("nightMode", webRtcManager.nightVisionEnabled)
                })
                delay(4000)
            }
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
            .setContentTitle("MakiBaby Sleep — Kamera")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onDestroy() {
        soundDetector.stop()
        signalingClient.disconnect()
        webRtcManager.release()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }
}
