package com.makibaby.sleep.webrtc

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import com.makibaby.sleep.signaling.SignalingClient
import com.makibaby.sleep.signaling.SignalingStatus
import com.makibaby.sleep.util.DeviceRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.ConcurrentHashMap

enum class WebRtcConnectionRoute {
    CONNECTING,
    DIRECT_P2P,
    TURN_RELAY,
    RECONNECTING,
    DISCONNECTED
}

enum class ConnectionQualityLabel(val labelSr: String) {
    UNKNOWN("Meri se..."),
    EXCELLENT("Odličan"),
    GOOD("Dobar"),
    WEAK("Slab"),
    UNSTABLE("Nestabilan")
}

enum class VideoQualityPreset(val width: Int, val height: Int, val fps: Int, val maxBitrateKbps: Int) {
    HIGH(1280, 720, 24, 1500),
    MEDIUM(854, 480, 20, 750),
    LOW(426, 240, 15, 320),
    BATTERY_SAVER(426, 240, 10, 240),
    AUTO(854, 480, 20, 900)
}

data class WebRtcStatsSnapshot(
    val route: WebRtcConnectionRoute = WebRtcConnectionRoute.DISCONNECTED,
    val rttMs: Long? = null,
    val bitrateKbps: Long? = null,
    val packetLossPercent: Double? = null,
    val quality: ConnectionQualityLabel = ConnectionQualityLabel.UNKNOWN,
    val lastUpdatedMillis: Long = 0L
)

interface VideoFrameProcessor {
    val shouldProcessI420: Boolean
    fun processFrame(i420: VideoFrame.I420Buffer, rotation: Int, timestampNs: Long): VideoFrame?
}

class WebRtcManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val signalingClient: SignalingClient,
    private val role: DeviceRole
) {
    companion object {
        private const val TAG = "MakiWebRtc"
        private const val OFFER_COOLDOWN_MS = 2200L
        private const val ICE_RESTART_COOLDOWN_MS = 6000L
    }

    val eglBase: EglBase = EglBase.create()

    private val peerConnectionFactory: PeerConnectionFactory
    private val peerConnections = ConcurrentHashMap<String, PeerConnection>()
    private val peerMutexes = ConcurrentHashMap<String, Mutex>()
    private val mediaMutex = Mutex()
    private val remoteDescriptionReady = ConcurrentHashMap<String, Boolean>()
    private val pendingIceCandidates = ConcurrentHashMap<String, MutableList<IceCandidate>>()
    private val iceRestartJobs = ConcurrentHashMap<String, Job>()
    private val lastOfferSentAt = ConcurrentHashMap<String, Long>()
    private val lastIceRestartAt = ConcurrentHashMap<String, Long>()

    private var localVideoTrack: VideoTrack? = null
    private var localAudioTrack: AudioTrack? = null
    private var remoteAudioTrack: AudioTrack? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var audioSource: AudioSource? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null

    private var statsJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var useFrontCamera = false
    private var lastBytesCount: Long = 0L
    private var lastBytesTimestampMs: Long = 0L

    @Volatile
    var isVideoMutedLocally: Boolean = false

    @Volatile
    var adminTargetDeviceId: String? = null

    var frameProcessor: VideoFrameProcessor? = null
    var iceServersProvider: (suspend () -> List<PeerConnection.IceServer>)? = null

    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack = _remoteVideoTrack.asStateFlow()

    private val _localPreviewTrack = MutableStateFlow<VideoTrack?>(null)
    val localPreviewTrack = _localPreviewTrack.asStateFlow()

    private val _isLocalAudioActive = MutableStateFlow(false)
    val isLocalAudioActive = _isLocalAudioActive.asStateFlow()

    private val _isLocalVideoActive = MutableStateFlow(false)
    val isLocalVideoActive = _isLocalVideoActive.asStateFlow()

    private val _stats = MutableStateFlow(WebRtcStatsSnapshot())
    val stats = _stats.asStateFlow()

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )

        val audioModule = JavaAudioDeviceModule.builder(context)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()

        peerConnectionFactory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioModule)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()

        registerNetworkChangeListener()
    }

    private fun mutexFor(peerId: String): Mutex = peerMutexes.computeIfAbsent(peerId) { Mutex() }

    private fun buildRtcConfig(iceServers: List<PeerConnection.IceServer>): PeerConnection.RTCConfiguration {
        val finalIceServers = iceServers.ifEmpty {
            listOf(
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
                PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
            )
        }
        return PeerConnection.RTCConfiguration(finalIceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceTransportsType = PeerConnection.IceTransportsType.ALL
        }
    }

    fun hasPeer(remotePeerId: String): Boolean = peerConnections.containsKey(remotePeerId)

    fun startLocalMedia(
        enableVideo: Boolean,
        enableAudio: Boolean = role == DeviceRole.CAMERA,
        quality: VideoQualityPreset = VideoQualityPreset.AUTO
    ) {
        scope.launch {
            setDynamicCameraMedia(enableAudio = enableAudio, enableVideo = enableVideo, quality = quality)
        }
    }

    /**
     * Nezavisno uključuje ili potpuno oslobađa lokalni mikrofon i kameru na uređaju.
     * Kada je opcija false, odgovarajući hardverski izvor se potpuno zatvara (Standby princip).
     */
    suspend fun setDynamicCameraMedia(
        enableAudio: Boolean,
        enableVideo: Boolean,
        quality: VideoQualityPreset = VideoQualityPreset.AUTO
    ): Boolean = mediaMutex.withLock {
        if (role != DeviceRole.CAMERA) return@withLock false
        var changed = false

        // 1. Audio (mikrofon)
        if (enableAudio && localAudioTrack == null) {
            createOrEnableLocalAudio(enabled = true)
            _isLocalAudioActive.value = localAudioTrack != null
            attachAudioTrackToPeers(localAudioTrack)
            changed = true
        } else if (!enableAudio && (localAudioTrack != null || audioSource != null)) {
            detachAudioTrackFromPeers()
            runCatching { localAudioTrack?.setEnabled(false) }
            runCatching { localAudioTrack?.dispose() }
            runCatching { audioSource?.dispose() }
            localAudioTrack = null
            audioSource = null
            _isLocalAudioActive.value = false
            changed = true
        }

        // 2. Video (kamera)
        if (enableVideo && localVideoTrack == null) {
            val started = startCameraCapturerInternal(quality)
            _isLocalVideoActive.value = started
            if (started) {
                attachVideoTrackToPeers(localVideoTrack)
                changed = true
            }
        } else if (!enableVideo && (localVideoTrack != null || videoCapturer != null || videoSource != null)) {
            detachVideoTrackFromPeers()
            stopCameraCapturerInternal()
            _isLocalVideoActive.value = false
            changed = true
        }

        if (changed && peerConnections.isNotEmpty()) {
            val servers = runCatching { iceServersProvider?.invoke() }.getOrNull().orEmpty()
            peerConnections.keys.forEach { pid ->
                createPeerAndOffer(pid, servers, forceIceRestart = false, bypassCooldown = true)
            }
        }
        changed
    }

    private fun startCameraCapturerInternal(quality: VideoQualityPreset): Boolean {
        val enumerator = Camera2Enumerator(context)
        val deviceName = enumerator.deviceNames.firstOrNull { name ->
            if (useFrontCamera) enumerator.isFrontFacing(name) else enumerator.isBackFacing(name)
        } ?: enumerator.deviceNames.firstOrNull() ?: return false

        return runCatching {
            val capturer = enumerator.createCapturer(deviceName, null) ?: return@runCatching false
            val texHelper = SurfaceTextureHelper.create("WebRtcCaptureThread", eglBase.eglBaseContext)
            val source = peerConnectionFactory.createVideoSource(false)

            val delegateObserver = source.capturerObserver
            val processingObserver = object : CapturerObserver {
                override fun onCapturerStarted(success: Boolean) = delegateObserver.onCapturerStarted(success)
                override fun onCapturerStopped() = delegateObserver.onCapturerStopped()
                override fun onFrameCaptured(frame: VideoFrame) {
                    val proc = frameProcessor
                    if (proc == null || !proc.shouldProcessI420) {
                        delegateObserver.onFrameCaptured(frame)
                        return
                    }
                    val i420 = frame.buffer.toI420()
                    if (i420 == null) {
                        delegateObserver.onFrameCaptured(frame)
                        return
                    }
                    try {
                        val processed = proc.processFrame(i420, frame.rotation, frame.timestampNs)
                        if (processed != null) {
                            try {
                                delegateObserver.onFrameCaptured(processed)
                            } finally {
                                processed.release()
                            }
                        } else {
                            delegateObserver.onFrameCaptured(frame)
                        }
                    } finally {
                        i420.release()
                    }
                }
            }

            capturer.initialize(texHelper, context, processingObserver)
            capturer.startCapture(quality.width, quality.height, quality.fps)

            videoCapturer = capturer
            surfaceTextureHelper = texHelper
            videoSource = source
            localVideoTrack = peerConnectionFactory.createVideoTrack("makibaby_video", source).apply {
                setEnabled(!isVideoMutedLocally)
            }
            _localPreviewTrack.value = localVideoTrack
            true
        }.getOrElse { err ->
            Log.e(TAG, "Failed to start Camera2 capturer: ${err.message}", err)
            stopCameraCapturerInternal()
            false
        }
    }

    private fun stopCameraCapturerInternal() {
        _localPreviewTrack.value = null
        runCatching { videoCapturer?.stopCapture() }
        runCatching { localVideoTrack?.dispose() }
        runCatching { videoCapturer?.dispose() }
        runCatching { videoSource?.dispose() }
        runCatching { surfaceTextureHelper?.dispose() }
        localVideoTrack = null
        videoCapturer = null
        videoSource = null
        surfaceTextureHelper = null
    }

    private fun attachAudioTrackToPeers(track: AudioTrack?) {
        if (track == null) return
        peerConnections.values.forEach { pc ->
            val audioTransceiver = pc.transceivers.firstOrNull {
                it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO
            }
            if (audioTransceiver != null) {
                runCatching {
                    audioTransceiver.sender.setTrack(track, false)
                    audioTransceiver.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV
                }
            } else {
                pc.addTrack(track, listOf("makibaby_stream"))
            }
        }
    }

    private fun detachAudioTrackFromPeers() {
        peerConnections.values.forEach { pc ->
            pc.transceivers.firstOrNull {
                it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO
            }?.let { transceiver ->
                runCatching {
                    transceiver.sender.setTrack(null, false)
                    transceiver.direction = RtpTransceiver.RtpTransceiverDirection.INACTIVE
                }
            }
        }
    }

    private fun attachVideoTrackToPeers(track: VideoTrack?) {
        if (track == null) return
        peerConnections.values.forEach { pc ->
            val videoTransceiver = pc.transceivers.firstOrNull {
                it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO
            }
            if (videoTransceiver != null) {
                runCatching {
                    videoTransceiver.sender.setTrack(track, false)
                    videoTransceiver.direction = RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
                }
            } else {
                pc.addTrack(track, listOf("makibaby_stream"))
            }
        }
    }

    private fun detachVideoTrackFromPeers() {
        peerConnections.values.forEach { pc ->
            pc.transceivers.firstOrNull {
                it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO
            }?.let { transceiver ->
                runCatching {
                    transceiver.sender.setTrack(null, false)
                    transceiver.direction = RtpTransceiver.RtpTransceiverDirection.INACTIVE
                }
            }
        }
    }

    private fun createOrEnableLocalAudio(enabled: Boolean) {
        if (role == DeviceRole.PARENT_TV || role == DeviceRole.ADMIN) return
        if (audioSource == null || localAudioTrack == null) {
            val audioConstraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            }
            audioSource = peerConnectionFactory.createAudioSource(audioConstraints)
            localAudioTrack = peerConnectionFactory.createAudioTrack("makibaby_audio", audioSource)
        }
        localAudioTrack?.setEnabled(enabled)
        _isLocalAudioActive.value = enabled
    }

    /**
     * Na roditeljskom telefonu se mikrofon otvara isključivo dok korisnik drži dugme "Govori bebi"
     * u aktivnom prednjem planu. Čim pusti dugme ili ode u pozadinu, mikrofon se odmah oslobađa.
     */
    fun setParentTalkbackActive(active: Boolean) {
        if (role != DeviceRole.PARENT_MOBILE) return
        scope.launch {
            if (active) {
                createOrEnableLocalAudio(enabled = true)
                var needsRenegotiation = false
                peerConnections.values.forEach { pc ->
                    val audioTransceiver = pc.transceivers.firstOrNull {
                        it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO
                    }
                    if (audioTransceiver != null) {
                        runCatching {
                            audioTransceiver.sender.setTrack(localAudioTrack, false)
                            if (audioTransceiver.direction != RtpTransceiver.RtpTransceiverDirection.SEND_RECV) {
                                audioTransceiver.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV
                                needsRenegotiation = true
                            }
                        }
                    } else {
                        localAudioTrack?.let { pc.addTrack(it, listOf("makibaby_stream")) }
                        needsRenegotiation = true
                    }
                }
                if (needsRenegotiation && signalingClient.status.value == SignalingStatus.CONNECTED) {
                    signalingClient.send(JSONObject().put("type", "request-offer"))
                }
            } else {
                peerConnections.values.forEach { pc ->
                    pc.transceivers.firstOrNull {
                        it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO
                    }?.let { transceiver ->
                        runCatching { transceiver.sender.setTrack(null, false) }
                    }
                }
                localAudioTrack?.setEnabled(false)
                runCatching { localAudioTrack?.dispose() }
                runCatching { audioSource?.dispose() }
                localAudioTrack = null
                audioSource = null
                _isLocalAudioActive.value = false
            }
        }
    }

    fun setLocalAudioEnabled(enabled: Boolean) {
        if (role == DeviceRole.PARENT_TV || role == DeviceRole.ADMIN) return
        if (role == DeviceRole.PARENT_MOBILE) {
            setParentTalkbackActive(enabled)
            return
        }
        localAudioTrack?.setEnabled(enabled)
        _isLocalAudioActive.value = enabled && localAudioTrack != null
    }

    fun setLocalVideoEnabled(enabled: Boolean) {
        if (role != DeviceRole.CAMERA) return
        isVideoMutedLocally = !enabled
        localVideoTrack?.setEnabled(enabled)
        _isLocalVideoActive.value = enabled && localVideoTrack != null
    }

    fun setRemoteAudioVolume(volume0to1: Float) {
        remoteAudioTrack?.setVolume((volume0to1.coerceIn(0f, 1f) * 2.0).toDouble())
    }

    fun switchCamera() {
        if (role != DeviceRole.CAMERA) return
        useFrontCamera = !useFrontCamera
        videoCapturer?.switchCamera(null)
    }

    fun updateVideoQuality(preset: VideoQualityPreset) {
        if (role != DeviceRole.CAMERA) return
        runCatching {
            videoCapturer?.changeCaptureFormat(preset.width, preset.height, preset.fps)
        }
        peerConnections.values.forEach { pc ->
            pc.senders.firstOrNull { it.track()?.kind() == "video" }?.let { sender ->
                val params = sender.parameters
                params.encodings.forEach { encoding ->
                    encoding.maxBitrateBps = preset.maxBitrateKbps * 1000
                    encoding.maxFramerate = preset.fps
                }
                sender.parameters = params
            }
        }
    }

    fun updateActiveIceServers(iceServers: List<PeerConnection.IceServer>) {
        if (iceServers.isEmpty()) return
        val cfg = buildRtcConfig(iceServers)
        peerConnections.values.forEach { pc ->
            runCatching { pc.setConfiguration(cfg) }
        }
    }

    fun createPeerAndOffer(
        remotePeerId: String,
        iceServers: List<PeerConnection.IceServer>,
        forceIceRestart: Boolean = false,
        bypassCooldown: Boolean = false
    ) {
        if (role != DeviceRole.CAMERA) return
        scope.launch {
            mutexFor(remotePeerId).withLock {
                val now = System.currentTimeMillis()
                val existing = peerConnections[remotePeerId]
                if (existing != null && existing.signalingState() == PeerConnection.SignalingState.CLOSED) {
                    Log.d(TAG, "[CAMERA peer=$remotePeerId] Removing closed PeerConnection before offer")
                    cleanupPeerUnsafe(remotePeerId)
                }

                val activePc = peerConnections[remotePeerId]
                val lastSent = lastOfferSentAt[remotePeerId] ?: 0L
                if (!forceIceRestart && !bypassCooldown && activePc != null) {
                    if (activePc.signalingState() != PeerConnection.SignalingState.STABLE) {
                        Log.d(TAG, "[CAMERA peer=$remotePeerId] Skipping duplicate offer (state=${activePc.signalingState()})")
                        return@withLock
                    }
                    if (now - lastSent < OFFER_COOLDOWN_MS) {
                        Log.d(TAG, "[CAMERA peer=$remotePeerId] Cooldown skip offer (${now - lastSent}ms)")
                        return@withLock
                    }
                }

                val freshServers = runCatching { iceServersProvider?.invoke() }.getOrNull()?.ifEmpty { null } ?: iceServers
                val pc = getOrCreatePeerConnection(remotePeerId, freshServers) ?: return@withLock
                if (activePc != null) {
                    runCatching { pc.setConfiguration(buildRtcConfig(freshServers)) }
                }

                if (pc.signalingState() != PeerConnection.SignalingState.STABLE) {
                    Log.w(TAG, "[CAMERA peer=$remotePeerId] Rollback before new offer (state=${pc.signalingState()})")
                    awaitSetLocal(pc, SessionDescription(SessionDescription.Type.ROLLBACK, ""))
                }

                val shouldIceRestart = forceIceRestart ||
                    pc.iceConnectionState() == PeerConnection.IceConnectionState.DISCONNECTED ||
                    pc.iceConnectionState() == PeerConnection.IceConnectionState.FAILED

                val constraints = MediaConstraints().apply {
                    if (shouldIceRestart) {
                        mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
                    }
                }

                Log.d(TAG, "[CAMERA peer=$remotePeerId] Creating offer (iceRestart=$shouldIceRestart)")
                val offerResult = awaitCreateOffer(pc, constraints)
                val desc = offerResult.getOrNull() ?: run {
                    Log.w(TAG, "[CAMERA peer=$remotePeerId] createOffer failed: ${offerResult.exceptionOrNull()?.message}")
                    return@withLock
                }
                val setLocal = awaitSetLocal(pc, desc)
                if (setLocal.isFailure) {
                    Log.w(TAG, "[CAMERA peer=$remotePeerId] setLocal(offer) failed: ${setLocal.exceptionOrNull()?.message}")
                    return@withLock
                }
                lastOfferSentAt[remotePeerId] = System.currentTimeMillis()
                signalingClient.send(JSONObject().apply {
                    put("type", "offer")
                    put("targetPeerId", remotePeerId)
                    put("sdp", JSONObject().apply {
                        put("type", desc.type.canonicalForm())
                        put("sdp", desc.description)
                    })
                })
            }
        }
    }

    fun handleIncomingOffer(
        fromPeerId: String,
        sdpJson: JSONObject,
        iceServers: List<PeerConnection.IceServer>
    ) {
        scope.launch {
            mutexFor(fromPeerId).withLock {
                val stalePeers = peerConnections.keys.filter { it != fromPeerId }
                if (role != DeviceRole.CAMERA && stalePeers.isNotEmpty()) {
                    Log.d(TAG, "[${role.wireValue}] Cleaning stale peers $stalePeers before offer from $fromPeerId")
                    stalePeers.forEach { cleanupPeerUnsafe(it) }
                }

                val freshServers = runCatching { iceServersProvider?.invoke() }.getOrNull()?.ifEmpty { null } ?: iceServers
                val existing = peerConnections[fromPeerId]
                if (existing != null && existing.signalingState() == PeerConnection.SignalingState.CLOSED) {
                    cleanupPeerUnsafe(fromPeerId)
                }

                val pc = getOrCreatePeerConnection(fromPeerId, freshServers) ?: return@withLock
                if (existing != null) {
                    runCatching { pc.setConfiguration(buildRtcConfig(freshServers)) }
                }

                val currentState = pc.signalingState()
                if (currentState == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                    Log.w(TAG, "[${role.wireValue} peer=$fromPeerId] Glare resolved via local rollback")
                    awaitSetLocal(pc, SessionDescription(SessionDescription.Type.ROLLBACK, ""))
                } else if (currentState != PeerConnection.SignalingState.STABLE) {
                    Log.w(TAG, "[${role.wireValue} peer=$fromPeerId] Incoming offer while state=$currentState")
                }

                val sdp = SessionDescription(
                    SessionDescription.Type.fromCanonicalForm(sdpJson.getString("type")),
                    sdpJson.getString("sdp")
                )

                val setRemote = awaitSetRemote(pc, sdp)
                if (setRemote.isFailure) {
                    Log.w(TAG, "[${role.wireValue} peer=$fromPeerId] setRemote(offer) failed: ${setRemote.exceptionOrNull()?.message}")
                    return@withLock
                }
                remoteDescriptionReady[fromPeerId] = true
                flushPendingIce(fromPeerId, pc)

                val hasVideoInOffer = pc.transceivers.any {
                    it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO &&
                        it.direction != RtpTransceiver.RtpTransceiverDirection.INACTIVE
                }
                if (!hasVideoInOffer) {
                    _remoteVideoTrack.value = null
                }

                if (role == DeviceRole.PARENT_TV || role == DeviceRole.ADMIN) {
                    pc.transceivers.forEach { transceiver ->
                        runCatching {
                            if (transceiver.direction != RtpTransceiver.RtpTransceiverDirection.INACTIVE) {
                                transceiver.direction = RtpTransceiver.RtpTransceiverDirection.RECV_ONLY
                            }
                        }
                    }
                } else if (role == DeviceRole.PARENT_MOBILE && localAudioTrack != null) {
                    pc.transceivers.firstOrNull {
                        it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO
                    }?.let { transceiver ->
                        runCatching {
                            transceiver.sender.setTrack(localAudioTrack, false)
                            transceiver.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV
                        }
                    }
                }

                val answerRes = awaitCreateAnswer(pc, MediaConstraints())
                val answer = answerRes.getOrNull() ?: run {
                    Log.w(TAG, "[${role.wireValue} peer=$fromPeerId] createAnswer failed: ${answerRes.exceptionOrNull()?.message}")
                    return@withLock
                }
                val setLocal = awaitSetLocal(pc, answer)
                if (setLocal.isFailure) {
                    Log.w(TAG, "[${role.wireValue} peer=$fromPeerId] setLocal(answer) failed: ${setLocal.exceptionOrNull()?.message}")
                    return@withLock
                }
                Log.d(TAG, "[${role.wireValue} peer=$fromPeerId] Answer sent cleanly")
                signalingClient.send(JSONObject().apply {
                    put("type", "answer")
                    put("targetPeerId", fromPeerId)
                    adminTargetDeviceId?.takeIf { it.isNotBlank() }?.let { put("targetDeviceId", it) }
                    put("sdp", JSONObject().apply {
                        put("type", answer.type.canonicalForm())
                        put("sdp", answer.description)
                    })
                })
            }
        }
    }

    fun handleIncomingAnswer(fromPeerId: String, sdpJson: JSONObject) {
        scope.launch {
            mutexFor(fromPeerId).withLock {
                val pc = peerConnections[fromPeerId] ?: return@withLock
                if (pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                    Log.w(TAG, "[${role.wireValue} peer=$fromPeerId] Ignoring answer in state=${pc.signalingState()}")
                    return@withLock
                }
                val sdp = SessionDescription(
                    SessionDescription.Type.fromCanonicalForm(sdpJson.getString("type")),
                    sdpJson.getString("sdp")
                )
                val res = awaitSetRemote(pc, sdp)
                if (res.isSuccess) {
                    remoteDescriptionReady[fromPeerId] = true
                    flushPendingIce(fromPeerId, pc)
                    Log.d(TAG, "[${role.wireValue} peer=$fromPeerId] Remote answer applied")
                } else {
                    Log.w(TAG, "[${role.wireValue} peer=$fromPeerId] setRemote(answer) failed: ${res.exceptionOrNull()?.message}")
                }
            }
        }
    }

    fun handleIncomingIce(fromPeerId: String, iceJson: JSONObject) {
        val candidate = IceCandidate(
            iceJson.getString("sdpMid"),
            iceJson.getInt("sdpMLineIndex"),
            iceJson.getString("candidate")
        )
        val pc = peerConnections[fromPeerId]
        if (pc != null && remoteDescriptionReady[fromPeerId] == true) {
            pc.addIceCandidate(candidate)
        } else {
            pendingIceCandidates.getOrPut(fromPeerId) { mutableListOf() }.add(candidate)
        }
    }

    private fun flushPendingIce(remotePeerId: String, pc: PeerConnection) {
        val queued = pendingIceCandidates.remove(remotePeerId) ?: return
        queued.forEach { pc.addIceCandidate(it) }
    }

    private fun getOrCreatePeerConnection(
        remotePeerId: String,
        iceServers: List<PeerConnection.IceServer>
    ): PeerConnection? {
        peerConnections[remotePeerId]?.let { existing ->
            if (existing.signalingState() != PeerConnection.SignalingState.CLOSED) {
                return existing
            }
        }

        val rtcConfig = buildRtcConfig(iceServers)
        _stats.value = _stats.value.copy(route = WebRtcConnectionRoute.CONNECTING)
        Log.d(TAG, "[${role.wireValue} peer=$remotePeerId] Creating PeerConnection (iceCount=${rtcConfig.iceServers.size})")

        val pc = peerConnectionFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                signalingClient.send(JSONObject().apply {
                    put("type", "ice-candidate")
                    put("targetPeerId", remotePeerId)
                    adminTargetDeviceId?.takeIf { it.isNotBlank() }?.let { put("targetDeviceId", it) }
                    put("candidate", JSONObject().apply {
                        put("sdpMid", candidate.sdpMid)
                        put("sdpMLineIndex", candidate.sdpMLineIndex)
                        put("candidate", candidate.sdp)
                    })
                })
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                Log.d(TAG, "[${role.wireValue} peer=$remotePeerId] ICE state -> $state")
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> {
                        iceRestartJobs.remove(remotePeerId)?.cancel()
                        startStatsPolling(remotePeerId)
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        _stats.value = _stats.value.copy(
                            route = WebRtcConnectionRoute.RECONNECTING,
                            quality = ConnectionQualityLabel.UNSTABLE
                        )
                        if (role == DeviceRole.CAMERA) {
                            scheduleDebouncedIceRestart(remotePeerId, delayMs = 2800L, reason = "ICE_DISCONNECTED")
                        }
                    }
                    PeerConnection.IceConnectionState.FAILED -> {
                        _stats.value = _stats.value.copy(
                            route = WebRtcConnectionRoute.RECONNECTING,
                            quality = ConnectionQualityLabel.UNSTABLE
                        )
                        if (role == DeviceRole.CAMERA) {
                            scheduleDebouncedIceRestart(remotePeerId, delayMs = 400L, reason = "ICE_FAILED")
                        }
                    }
                    PeerConnection.IceConnectionState.CLOSED -> {
                        iceRestartJobs.remove(remotePeerId)?.cancel()
                        if (peerConnections.isEmpty()) {
                            _stats.value = WebRtcStatsSnapshot(route = WebRtcConnectionRoute.DISCONNECTED)
                        }
                    }
                    else -> Unit
                }
            }

            override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out MediaStream>) {
                val track = receiver.track()
                if (track is VideoTrack) {
                    _remoteVideoTrack.value = track
                } else if (track is AudioTrack) {
                    remoteAudioTrack = track
                }
            }

            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onAddStream(p0: MediaStream?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onDataChannel(p0: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        }) ?: return null

        if (role == DeviceRole.CAMERA) {
            localAudioTrack?.let { pc.addTrack(it, listOf("makibaby_stream")) }
            localVideoTrack?.let { pc.addTrack(it, listOf("makibaby_stream")) }
        }

        peerConnections[remotePeerId] = pc
        return pc
    }

    private fun scheduleDebouncedIceRestart(remotePeerId: String, delayMs: Long, reason: String) {
        if (role != DeviceRole.CAMERA) return
        if (iceRestartJobs[remotePeerId]?.isActive == true) {
            Log.d(TAG, "[CAMERA peer=$remotePeerId] ICE restart already scheduled, ignoring $reason")
            return
        }
        iceRestartJobs[remotePeerId] = scope.launch {
            delay(delayMs)
            val pc = peerConnections[remotePeerId] ?: return@launch
            val state = pc.iceConnectionState()
            if (state == PeerConnection.IceConnectionState.CONNECTED || state == PeerConnection.IceConnectionState.COMPLETED) {
                Log.d(TAG, "[CAMERA peer=$remotePeerId] Recovered before restart ($reason)")
                return@launch
            }
            val now = System.currentTimeMillis()
            val prevRestart = lastIceRestartAt[remotePeerId] ?: 0L
            if (now - prevRestart < ICE_RESTART_COOLDOWN_MS) {
                Log.d(TAG, "[CAMERA peer=$remotePeerId] ICE restart cooldown active (${now - prevRestart}ms)")
                return@launch
            }
            lastIceRestartAt[remotePeerId] = now
            Log.d(TAG, "[CAMERA peer=$remotePeerId] Executing debounced ICE restart ($reason)")
            val servers = runCatching { iceServersProvider?.invoke() }.getOrNull().orEmpty()
            createPeerAndOffer(remotePeerId, servers, forceIceRestart = true)
        }
    }

    private suspend fun awaitCreateOffer(pc: PeerConnection, constraints: MediaConstraints): Result<SessionDescription> {
        val def = CompletableDeferred<Result<SessionDescription>>()
        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) { def.complete(Result.success(desc)) }
            override fun onCreateFailure(err: String?) { def.complete(Result.failure(IllegalStateException(err ?: "createOffer failed"))) }
            override fun onSetSuccess() {}
            override fun onSetFailure(err: String?) {}
        }, constraints)
        return def.await()
    }

    private suspend fun awaitCreateAnswer(pc: PeerConnection, constraints: MediaConstraints): Result<SessionDescription> {
        val def = CompletableDeferred<Result<SessionDescription>>()
        pc.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) { def.complete(Result.success(desc)) }
            override fun onCreateFailure(err: String?) { def.complete(Result.failure(IllegalStateException(err ?: "createAnswer failed"))) }
            override fun onSetSuccess() {}
            override fun onSetFailure(err: String?) {}
        }, constraints)
        return def.await()
    }

    private suspend fun awaitSetLocal(pc: PeerConnection, desc: SessionDescription): Result<Unit> {
        val def = CompletableDeferred<Result<Unit>>()
        pc.setLocalDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onCreateFailure(p0: String?) {}
            override fun onSetSuccess() { def.complete(Result.success(Unit)) }
            override fun onSetFailure(err: String?) { def.complete(Result.failure(IllegalStateException(err ?: "setLocal failed"))) }
        }, desc)
        return def.await()
    }

    private suspend fun awaitSetRemote(pc: PeerConnection, desc: SessionDescription): Result<Unit> {
        val def = CompletableDeferred<Result<Unit>>()
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onCreateFailure(p0: String?) {}
            override fun onSetSuccess() { def.complete(Result.success(Unit)) }
            override fun onSetFailure(err: String?) { def.complete(Result.failure(IllegalStateException(err ?: "setRemote failed"))) }
        }, desc)
        return def.await()
    }

    private fun startStatsPolling(remotePeerId: String) {
        statsJob?.cancel()
        lastBytesCount = 0L
        lastBytesTimestampMs = System.currentTimeMillis()
        statsJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                val pc = peerConnections[remotePeerId] ?: break
                pc.getStats { report ->
                    var route = WebRtcConnectionRoute.DIRECT_P2P
                    var rttMs: Long? = null
                    var totalBytes = 0L
                    var packetsReceivedOrSent = 0L
                    var packetsLost = 0L
                    val statsMap = report.statsMap

                    for (stat in statsMap.values) {
                        if (stat.type == "candidate-pair" && stat.members["state"] == "succeeded") {
                            val rttSec = stat.members["currentRoundTripTime"] as? Number
                            if (rttSec != null) rttMs = (rttSec.toDouble() * 1000).toLong()
                            val localCandId = stat.members["localCandidateId"] as? String
                            val localCand = localCandId?.let { statsMap[it] }
                            val candType = localCand?.members?.get("candidateType") as? String
                            if (candType == "relay") {
                                route = WebRtcConnectionRoute.TURN_RELAY
                            }
                        } else if (role != DeviceRole.CAMERA && stat.type == "inbound-rtp") {
                            val bytes = (stat.members["bytesReceived"] as? Number)?.toLong() ?: 0L
                            val pkts = (stat.members["packetsReceived"] as? Number)?.toLong() ?: 0L
                            val lost = (stat.members["packetsLost"] as? Number)?.toLong() ?: 0L
                            totalBytes += bytes
                            packetsReceivedOrSent += pkts
                            if (lost > 0) packetsLost += lost
                        } else if (role == DeviceRole.CAMERA && stat.type == "outbound-rtp") {
                            val bytes = (stat.members["bytesSent"] as? Number)?.toLong() ?: 0L
                            val pkts = (stat.members["packetsSent"] as? Number)?.toLong() ?: 0L
                            totalBytes += bytes
                            packetsReceivedOrSent += pkts
                        } else if (role == DeviceRole.CAMERA && stat.type == "remote-inbound-rtp") {
                            val lost = (stat.members["packetsLost"] as? Number)?.toLong() ?: 0L
                            if (lost > 0) packetsLost += lost
                        }
                    }

                    val now = System.currentTimeMillis()
                    val elapsedMs = (now - lastBytesTimestampMs).coerceAtLeast(1L)
                    val bitrateKbps = if (lastBytesCount > 0L && totalBytes >= lastBytesCount) {
                        (((totalBytes - lastBytesCount) * 8L) / elapsedMs)
                    } else null
                    if (totalBytes > 0L) {
                        lastBytesCount = totalBytes
                        lastBytesTimestampMs = now
                    }

                    val totalPkts = packetsReceivedOrSent + packetsLost
                    val lossPct = if (totalPkts > 20L) {
                        (packetsLost.toDouble() * 100.0) / totalPkts.toDouble()
                    } else null

                    val quality = evaluateConnectionQuality(rttMs, lossPct, bitrateKbps)

                    _stats.value = WebRtcStatsSnapshot(
                        route = route,
                        rttMs = rttMs,
                        bitrateKbps = bitrateKbps,
                        packetLossPercent = lossPct,
                        quality = quality,
                        lastUpdatedMillis = now
                    )
                }
                delay(2500)
            }
        }
    }

    private fun evaluateConnectionQuality(
        rttMs: Long?,
        lossPct: Double?,
        bitrateKbps: Long?
    ): ConnectionQualityLabel {
        if (rttMs == null && lossPct == null) return ConnectionQualityLabel.UNKNOWN
        val rtt = rttMs ?: 0L
        val loss = lossPct ?: 0.0
        return when {
            loss >= 6.0 || rtt >= 480L -> ConnectionQualityLabel.UNSTABLE
            loss >= 2.5 || rtt >= 260L || (bitrateKbps != null && bitrateKbps in 1L..90L) -> ConnectionQualityLabel.WEAK
            loss < 1.0 && rtt < 120L -> ConnectionQualityLabel.EXCELLENT
            else -> ConnectionQualityLabel.GOOD
        }
    }

    private fun registerNetworkChangeListener() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Log.d(TAG, "[${role.wireValue}] Network available -> triggering signaling check")
                signalingClient.triggerImmediateReconnect()
                if (role == DeviceRole.CAMERA) {
                    peerConnections.forEach { (peerId, pc) ->
                        val st = pc.iceConnectionState()
                        if (st == PeerConnection.IceConnectionState.DISCONNECTED || st == PeerConnection.IceConnectionState.FAILED) {
                            scheduleDebouncedIceRestart(peerId, delayMs = 1200L, reason = "NETWORK_AVAILABLE")
                        }
                    }
                }
            }

            override fun onLost(network: Network) {
                val active = cm.activeNetwork
                if (active == null) {
                    Log.d(TAG, "[${role.wireValue}] Active network lost")
                    _stats.value = _stats.value.copy(
                        route = WebRtcConnectionRoute.RECONNECTING,
                        quality = ConnectionQualityLabel.UNSTABLE
                    )
                }
            }
        }
        networkCallback = cb
        cm.registerNetworkCallback(request, cb)
    }

    private fun cleanupPeerUnsafe(peerId: String) {
        iceRestartJobs.remove(peerId)?.cancel()
        remoteDescriptionReady.remove(peerId)
        pendingIceCandidates.remove(peerId)
        lastOfferSentAt.remove(peerId)
        lastIceRestartAt.remove(peerId)
        peerConnections.remove(peerId)?.let { runCatching { it.close() } }
    }

    fun resetPeersForReconnect() {
        Log.d(TAG, "[${role.wireValue}] Resetting all peers (${peerConnections.size})")
        statsJob?.cancel()
        iceRestartJobs.values.forEach { it.cancel() }
        iceRestartJobs.clear()
        remoteDescriptionReady.clear()
        pendingIceCandidates.clear()
        lastOfferSentAt.clear()
        lastIceRestartAt.clear()
        peerConnections.values.forEach {
            runCatching { it.close() }
        }
        peerConnections.clear()
        _remoteVideoTrack.value = null
        remoteAudioTrack = null
        _stats.value = WebRtcStatsSnapshot(route = WebRtcConnectionRoute.CONNECTING)
    }

    fun removePeer(peerId: String) {
        scope.launch {
            mutexFor(peerId).withLock {
                Log.d(TAG, "[${role.wireValue} peer=$peerId] Removing peer")
                cleanupPeerUnsafe(peerId)
                if (peerConnections.isEmpty()) {
                    statsJob?.cancel()
                    _remoteVideoTrack.value = null
                    remoteAudioTrack = null
                    _stats.value = WebRtcStatsSnapshot(route = WebRtcConnectionRoute.DISCONNECTED)
                }
            }
        }
    }

    fun release() {
        statsJob?.cancel()
        iceRestartJobs.values.forEach { it.cancel() }
        iceRestartJobs.clear()
        networkCallback?.let {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            try {
                cm.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        peerConnections.values.forEach { runCatching { it.close() } }
        peerConnections.clear()
        _remoteVideoTrack.value = null
        remoteAudioTrack = null
        stopCameraCapturerInternal()
        runCatching { localAudioTrack?.dispose() }
        runCatching { audioSource?.dispose() }
        localAudioTrack = null
        audioSource = null
        _isLocalAudioActive.value = false
        _isLocalVideoActive.value = false
        runCatching { peerConnectionFactory.dispose() }
        runCatching { eglBase.release() }
    }
}
