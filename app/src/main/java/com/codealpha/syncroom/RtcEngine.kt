package com.codealpha.syncroom

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.*

class RtcEngine(private val context: Context, private val send: (String, JSONObject) -> Unit,
                private val remoteVideo: (String, VideoTrack) -> Unit, private val report: (String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val egl = EglBase.create()
    val eglContext: EglBase.Context get() = egl.eglBaseContext
    private val factory: PeerConnectionFactory
    private var camera: VideoCapturer? = null
    private var screen: ScreenCapturerAndroid? = null
    private var texture: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var audioSource: AudioSource? = null
    private var screenSource: VideoSource? = null
    private var screenTexture: SurfaceTextureHelper? = null
    private var screenTrack: VideoTrack? = null
    var video: VideoTrack? = null
        private set
    var audio: AudioTrack? = null
        private set
    val sharing get() = screenTrack != null
    private val connections = mutableMapOf<String, PeerConnection>()
    private val pending = mutableMapOf<String, MutableList<IceCandidate>>()
    private var servers = listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext)).createPeerConnectionFactory()
    }
    fun configure(json: JSONObject) {
        val list = json.optJSONArray("iceServers") ?: return
        val result = mutableListOf<PeerConnection.IceServer>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val urls = item.optString("urls")
            if (urls.isEmpty()) continue
            result.add(PeerConnection.IceServer.builder(urls).setUsername(item.optString("username"))
                .setPassword(item.optString("credential")).createIceServer())
        }
        if (result.isNotEmpty()) servers = result
    }
    fun startMedia(withCamera: Boolean, withMic: Boolean) {
        if (withCamera && video == null) runCatching {
            val enumerator = Camera2Enumerator(context)
            val isEmulator = Build.FINGERPRINT.startsWith("generic", ignoreCase = true) ||
                Build.MODEL.contains("sdk_gphone", ignoreCase = true) ||
                Build.PRODUCT.contains("sdk_gphone", ignoreCase = true)
            // Never fall back to Webcam0 on the emulator because it can expose the host webcam.
            // The AVD rear camera should be VirtualScene for a safe demo source.
            val name = if (isEmulator) {
                enumerator.deviceNames.firstOrNull { enumerator.isBackFacing(it) }
                    ?: error("Emulator VirtualScene rear camera is unavailable. Set the AVD rear camera to VirtualScene.")
            } else {
                enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
                    ?: enumerator.deviceNames.firstOrNull()
            } ?: enumerator.deviceNames.firstOrNull()
            camera = name?.let { enumerator.createCapturer(it, null) }
            val capturer = camera ?: error("No camera available")
            texture = SurfaceTextureHelper.create("CameraCapture", egl.eglBaseContext)
            videoSource = factory.createVideoSource(false)
            capturer.initialize(texture, context, videoSource!!.capturerObserver)
            capturer.startCapture(640, 480, 24)
            video = factory.createVideoTrack("camera", videoSource)
        }.onFailure { report("Emulator camera unavailable: ${it.message ?: "no camera source found"}") }
        if (withMic && audio == null) runCatching {
            audioSource = factory.createAudioSource(MediaConstraints())
            audio = factory.createAudioTrack("microphone", audioSource)
        }.onFailure { report("Microphone unavailable: ${it.message}") }
    }
    fun localVideo() = screenTrack ?: video
    private abstract class Sdp : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }
    private fun sendDescription(id: String, description: SessionDescription) {
        val type = description.type.canonicalForm()
        send(id, JSONObject().put("type", type).put("description", JSONObject().put("type", type).put("sdp", description.description)))
    }
    private fun peer(id: String): PeerConnection {
        connections[id]?.let { return it }
        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                if (state == PeerConnection.IceConnectionState.FAILED) main.post { report("Call connection failed. Check the network or TURN settings.") }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate != null) main.post { send(id, JSONObject().put("type", "ice").put("candidate", JSONObject()
                    .put("candidate", candidate.sdp).put("sdpMid", candidate.sdpMid).put("sdpMLineIndex", candidate.sdpMLineIndex))) }
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {
                stream?.videoTracks?.firstOrNull()?.let { main.post { remoteVideo(id, it) } }
            }
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                (receiver?.track() as? VideoTrack)?.let { main.post { remoteVideo(id, it) } }
            }
        }
        val pc = factory.createPeerConnection(PeerConnection.RTCConfiguration(servers), observer)
            ?: error("Could not create peer connection")
        connections[id] = pc; pending[id] = mutableListOf()
        audio?.let { pc.addTrack(it, listOf("syncroom")) }
        localVideo()?.let { pc.addTrack(it, listOf("syncroom")) }
        return pc
    }
    fun offer(id: String) {
        val pc = peer(id)
        pc.createOffer(object : Sdp() {
            override fun onCreateSuccess(d: SessionDescription?) {
                if (d == null) return
                pc.setLocalDescription(object : Sdp() {
                    override fun onSetSuccess() { main.post { sendDescription(id, d) } }
                    override fun onSetFailure(error: String?) { main.post { report(error ?: "Offer failed") } }
                }, d)
            }
            override fun onCreateFailure(error: String?) { main.post { report(error ?: "Offer failed") } }
        }, MediaConstraints())
    }
    fun signal(id: String, data: JSONObject) {
        runCatching {
            val pc = peer(id)
            if (data.optString("type") == "ice") {
                val c = data.getJSONObject("candidate")
                val candidate = IceCandidate(c.optString("sdpMid"), c.optInt("sdpMLineIndex"), c.optString("candidate"))
                if (pc.remoteDescription == null) pending[id]?.add(candidate) else pc.addIceCandidate(candidate)
                return
            }
            val desc = data.getJSONObject("description")
            val d = SessionDescription(SessionDescription.Type.fromCanonicalForm(desc.getString("type")), desc.getString("sdp"))
            pc.setRemoteDescription(object : Sdp() {
                override fun onSetSuccess() { main.post {
                    pending[id]?.forEach { pc.addIceCandidate(it) }; pending[id]?.clear()
                    if (d.type == SessionDescription.Type.OFFER) answer(id, pc)
                } }
                override fun onSetFailure(error: String?) { main.post { report(error ?: "Remote description failed") } }
            }, d)
        }.onFailure { report(it.message ?: "Signaling failed") }
    }
    private fun answer(id: String, pc: PeerConnection) {
        pc.createAnswer(object : Sdp() {
            override fun onCreateSuccess(d: SessionDescription?) {
                if (d == null) return
                pc.setLocalDescription(object : Sdp() {
                    override fun onSetSuccess() { main.post { sendDescription(id, d) } }
                    override fun onSetFailure(error: String?) { main.post { report(error ?: "Answer failed") } }
                }, d)
            }
            override fun onCreateFailure(error: String?) { main.post { report(error ?: "Answer failed") } }
        }, MediaConstraints())
    }
    private fun switchVideo(track: VideoTrack?) {
        for (pc in connections.values) for (sender in pc.senders) {
            if (sender.track()?.kind() == "video") sender.setTrack(track, false)
        }
    }
    fun startScreen(data: Intent, onStop: () -> Unit) {
        if (screen != null) return
        runCatching {
            val capturer = ScreenCapturerAndroid(data, object : MediaProjection.Callback() {
                override fun onStop() { main.post { onStop() } }
            })
            screen = capturer
            screenTexture = SurfaceTextureHelper.create("ScreenCapture", egl.eglBaseContext)
            screenSource = factory.createVideoSource(true)
            capturer.initialize(screenTexture, context, screenSource!!.capturerObserver)
            capturer.startCapture(1280, 720, 15)
            screenTrack = factory.createVideoTrack("screen", screenSource)
            switchVideo(screenTrack)
        }.onFailure { stopScreen(); report(it.message ?: "Screen sharing failed"); onStop() }
    }
    fun stopScreen() {
        if (screen == null) return
        switchVideo(video)
        runCatching { screen?.stopCapture() }; screen?.dispose(); screen = null
        screenTrack?.dispose(); screenTrack = null; screenSource?.dispose(); screenSource = null
        screenTexture?.dispose(); screenTexture = null
    }
    fun remove(id: String) { connections.remove(id)?.let { it.close(); it.dispose() }; pending.remove(id) }
    fun stopMedia() {
        connections.keys.toList().forEach { remove(it) }; stopScreen()
        runCatching { camera?.stopCapture() }; camera?.dispose(); camera = null
        video?.dispose(); video = null; audio?.dispose(); audio = null
        videoSource?.dispose(); videoSource = null; audioSource?.dispose(); audioSource = null
        texture?.dispose(); texture = null
    }
    fun dispose() { stopMedia(); factory.dispose(); egl.release() }
}
