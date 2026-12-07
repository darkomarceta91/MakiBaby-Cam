package com.makibaby.sleep.webrtc

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.makibaby.sleep.detection.MotionDetector
import com.makibaby.sleep.detection.NightVisionProcessor
import com.makibaby.sleep.signaling.SignalingClient
import com.makibaby.sleep.util.DeviceRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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

enum class VideoQualityPreset(val width: Int, val height: Int, val fps: Int, val maxBitrateKbps: Int) {
    HIGH(1280, 720, 24, 1500),
    MEDIUM(854, 480, 20, 750),
    LOW(426, 240, 15, 320),
    AUTO(854, 480, 20, 900)
}

data class WebRtcStatsSnapshot(
    val route: WebRtcConnectionRoute = WebRtcConnectionRoute.DISCONNECTED,
    val rttMs: Long? = null,
    val bitrateKbps: Long? = null
)

class WebRtcManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val signalingClient: SignalingClient,
    private val role: DeviceRole
) {
    val eglBase: EglBase = EglBase.create()

    private val peerConnectionFactory: PeerConnectionFactory
    private val peerConnections = ConcurrentHashMap<String, PeerConnection>()
    private val remoteDescriptionReady = ConcurrentHashMap<String, Boolean>()
    private val pendingIceCandidates = ConcurrentHashMap<String, MutableList<IceCandidate>>()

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

    @Volatile
    var nightVisionEnabled: Boolean = false

    var motionDetector: MotionDetector? = null

    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack = _remoteVideoTrack.asStateFlow()

    private val _localPreviewTrack = MutableStateFlow<VideoTrack?>(null)
    val localPreviewTrack = _localPreviewTrack.asStateFlow()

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

    fun startLocalMedia(
        enableVideo: Boolean,
        enableAudio: Boolean = role != DeviceRole.PARENT_TV,
        quality: VideoQualityPreset = VideoQualityPreset.AUTO
    ) {
        if (role != DeviceRole.PARENT_TV && enableAudio) {
            val audioConstraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            }
            audioSource = peerConnectionFactory.createAudioSource(audioConstraints)
            localAudioTrack = peerConnectionFactory.createAudioTrack("makibaby_audio", audioSource).apply {
                setEnabled(role == DeviceRole.CAMERA)
            }
        }

        if (role == DeviceRole.CAMERA && enableVideo) {
            val enumerator = Camera2Enumerator(context)
            val deviceName = enumerator.deviceNames.firstOrNull { name ->
                if (useFrontCamera) enumerator.isFrontFacing(name) else enumerator.isBackFacing(name)
            } ?: enumerator.deviceNames.firstOrNull()

            if (deviceName != null) {
                videoCapturer = enumerator.createCapturer(deviceName, null)
                surfaceTextureHelper = SurfaceTextureHelper.create("WebRtcCaptureThread", eglBase.eglBaseContext)
                videoSource = peerConnectionFactory.createVideoSource(false)

                val delegateObserver = videoSource!!.capturerObserver
                val processingObserver = object : CapturerObserver {
                    override fun onCapturerStarted(success: Boolean) = delegateObserver.onCapturerStarted(success)
                    override fun onCapturerStopped() = delegateObserver.onCapturerStopped()
                    override fun onFrameCaptured(frame: VideoFrame) {
                        val analyzer = motionDetector
                        val needI420 = nightVisionEnabled || (analyzer != null && analyzer.enabled)
                        if (!needI420) {
                            delegateObserver.onFrameCaptured(frame)
                            return
                        }

                        val i420 = frame.buffer.toI420()
                        if (i420 == null) {
                            delegateObserver.onFrameCaptured(frame)
                            return
                        }
                        try {
                            analyzer?.analyzeI420(i420)
                            if (nightVisionEnabled) {
                                val enhanced = NightVisionProcessor.enhanceI420Frame(
                                    i420,
                                    frame.rotation,
                                    frame.timestampNs
                                )
                                try {
                                    delegateObserver.onFrameCaptured(enhanced)
                                } finally {
                                    enhanced.release()
                                }
                            } else {
                                delegateObserver.onFrameCaptured(frame)
                            }
                        } finally {
                            i420.release()
                        }
                    }
                }

                videoCapturer?.initialize(surfaceTextureHelper, context, processingObserver)
                videoCapturer?.startCapture(quality.width, quality.height, quality.fps)
                localVideoTrack = peerConnectionFactory.createVideoTrack("makibaby_video", videoSource)
                _localPreviewTrack.value = localVideoTrack
            }
        }
    }

    fun setLocalAudioEnabled(enabled: Boolean) {
        if (role == DeviceRole.PARENT_TV) return
        localAudioTrack?.setEnabled(enabled)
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
        videoCapturer?.changeCaptureFormat(preset.width, preset.height, preset.fps)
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

    fun createPeerAndOffer(remotePeerId: String, iceServers: List<PeerConnection.IceServer>) {
        if (role != DeviceRole.CAMERA) return
        val pc = getOrCreatePeerConnection(remotePeerId, iceServers) ?: return
        pc.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(desc: SessionDescription) {
                pc.setLocalDescription(SimpleSdpObserver(), desc)
                signalingClient.send(JSONObject().apply {
                    put("type", "offer")
                    put("targetPeerId", remotePeerId)
                    put("sdp", JSONObject().apply {
                        put("type", desc.type.canonicalForm())
                        put("sdp", desc.description)
                    })
                })
            }
        }, MediaConstraints())
    }

    fun handleIncomingOffer(
        fromPeerId: String,
        sdpJson: JSONObject,
        iceServers: List<PeerConnection.IceServer>
    ) {
        val pc = getOrCreatePeerConnection(fromPeerId, iceServers) ?: return
        val sdp = SessionDescription(
            SessionDescription.Type.fromCanonicalForm(sdpJson.getString("type")),
            sdpJson.getString("sdp")
        )
        pc.setRemoteDescription(object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                remoteDescriptionReady[fromPeerId] = true
                flushPendingIce(fromPeerId, pc)

                // Strogi RECV_ONLY za TV prijemnik
                if (role == DeviceRole.PARENT_TV) {
                    pc.transceivers.forEach { transceiver ->
                        runCatching {
                            transceiver.direction = RtpTransceiver.RtpTransceiverDirection.RECV_ONLY
                        }
                    }
                }

                pc.createAnswer(object : SimpleSdpObserver() {
                    override fun onCreateSuccess(answer: SessionDescription) {
                        pc.setLocalDescription(SimpleSdpObserver(), answer)
                        signalingClient.send(JSONObject().apply {
                            put("type", "answer")
                            put("targetPeerId", fromPeerId)
                            put("sdp", JSONObject().apply {
                                put("type", answer.type.canonicalForm())
                                put("sdp", answer.description)
                            })
                        })
                    }
                }, MediaConstraints())
            }
        }, sdp)
    }

    fun handleIncomingAnswer(fromPeerId: String, sdpJson: JSONObject) {
        val pc = peerConnections[fromPeerId] ?: return
        val sdp = SessionDescription(
            SessionDescription.Type.fromCanonicalForm(sdpJson.getString("type")),
            sdpJson.getString("sdp")
        )
        pc.setRemoteDescription(object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                remoteDescriptionReady[fromPeerId] = true
                flushPendingIce(fromPeerId, pc)
            }
        }, sdp)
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
        peerConnections[remotePeerId]?.let { return it }

        val finalIceServers = iceServers.ifEmpty {
            listOf(
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
                PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
            )
        }

        val rtcConfig = PeerConnection.RTCConfiguration(finalIceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceTransportsType = PeerConnection.IceTransportsType.ALL
        }

        val pc = peerConnectionFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                signalingClient.send(JSONObject().apply {
                    put("type", "ice-candidate")
                    put("targetPeerId", remotePeerId)
                    put("candidate", JSONObject().apply {
                        put("sdpMid", candidate.sdpMid)
                        put("sdpMLineIndex", candidate.sdpMLineIndex)
                        put("candidate", candidate.sdp)
                    })
                })
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> startStatsPolling(remotePeerId)
                    PeerConnection.IceConnectionState.DISCONNECTED,
                    PeerConnection.IceConnectionState.FAILED -> {
                        _stats.value = _stats.value.copy(route = WebRtcConnectionRoute.RECONNECTING)
                        if (role == DeviceRole.CAMERA) createOfferWithIceRestart(remotePeerId)
                    }
                    PeerConnection.IceConnectionState.CLOSED -> {
                        _stats.value = _stats.value.copy(route = WebRtcConnectionRoute.DISCONNECTED)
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

        if (role != DeviceRole.PARENT_TV) {
            localAudioTrack?.let { pc.addTrack(it, listOf("makibaby_stream")) }
            localVideoTrack?.let { pc.addTrack(it, listOf("makibaby_stream")) }
        }

        peerConnections[remotePeerId] = pc
        return pc
    }

    private fun createOfferWithIceRestart(remotePeerId: String) {
        val pc = peerConnections[remotePeerId] ?: return
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
        }
        pc.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(desc: SessionDescription) {
                pc.setLocalDescription(SimpleSdpObserver(), desc)
                signalingClient.send(JSONObject().apply {
                    put("type", "offer")
                    put("targetPeerId", remotePeerId)
                    put("sdp", JSONObject().apply {
                        put("type", desc.type.canonicalForm())
                        put("sdp", desc.description)
                    })
                })
            }
        }, constraints)
    }

    private fun startStatsPolling(remotePeerId: String) {
        statsJob?.cancel()
        statsJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                val pc = peerConnections[remotePeerId] ?: break
                pc.getStats { report ->
                    var route = WebRtcConnectionRoute.DIRECT_P2P
                    var rttMs: Long? = null
                    val statsMap = report.statsMap
                    for (stat in statsMap.values) {
                        if (stat.type == "candidate-pair" && stat.members["state"] == "succeeded") {
                            val rttSec = (stat.members["currentRoundTripTime"] as? Double)
                            if (rttSec != null) rttMs = (rttSec * 1000).toLong()
                            val localCandId = stat.members["localCandidateId"] as? String
                            val localCand = localCandId?.let { statsMap[it] }
                            val candType = localCand?.members?.get("candidateType") as? String
                            if (candType == "relay") {
                                route = WebRtcConnectionRoute.TURN_RELAY
                            }
                        }
                    }
                    _stats.value = WebRtcStatsSnapshot(route = route, rttMs = rttMs)
                }
                delay(2500)
            }
        }
    }

    private fun registerNetworkChangeListener() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                signalingClient.triggerImmediateReconnect()
                if (role == DeviceRole.CAMERA) {
                    peerConnections.keys.forEach { createOfferWithIceRestart(it) }
                }
            }
        }
        networkCallback = cb
        cm.registerNetworkCallback(request, cb)
    }

    fun removePeer(peerId: String) {
        remoteDescriptionReady.remove(peerId)
        pendingIceCandidates.remove(peerId)
        peerConnections.remove(peerId)?.close()
    }

    fun release() {
        statsJob?.cancel()
        networkCallback?.let {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            try {
                cm.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        peerConnections.values.forEach { it.close() }
        peerConnections.clear()
        try {
            videoCapturer?.stopCapture()
        } catch (_: Exception) {
        }
        videoCapturer?.dispose()
        videoSource?.dispose()
        audioSource?.dispose()
        surfaceTextureHelper?.dispose()
        peerConnectionFactory.dispose()
        eglBase.release()
    }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(err: String?) {}
        override fun onSetFailure(err: String?) {}
    }
}
