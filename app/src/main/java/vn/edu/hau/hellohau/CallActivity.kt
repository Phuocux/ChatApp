package vn.edu.hau.hellohau

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.webrtc.*
import vn.edu.hau.hellohau.socket.AvatarLoader
import vn.edu.hau.hellohau.socket.CallManager
import vn.edu.hau.hellohau.socket.SocketManager
import java.util.UUID

/**
 * Màn hình đang gọi (thoại hoặc video). Âm thanh/hình đi thẳng giữa 2 máy bằng WebRTC,
 * server LAN chỉ chuyển tín hiệu kết nối (offer / answer / ICE).
 *
 * Người gọi: gửi lời mời -> chờ bên kia nghe máy -> tạo offer.
 * Người nghe: đã bấm Nghe ở IncomingCallActivity -> chờ offer -> trả answer.
 */
class CallActivity : AppCompatActivity(), CallManager.Listener {

    companion object {
        const val EXTRA_PEER = "PEER"
        const val EXTRA_VIDEO = "VIDEO"
        const val EXTRA_CALL_ID = "CALL_ID"
        const val EXTRA_IS_CALLER = "IS_CALLER"
        private const val CONNECT_TIMEOUT_MS = 30_000L
    }

    private lateinit var localView: SurfaceViewRenderer
    private lateinit var remoteView: SurfaceViewRenderer
    private lateinit var tvStatus: TextView
    private lateinit var layoutInfo: View
    private lateinit var btnMute: ImageButton
    private lateinit var btnSpeaker: ImageButton

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var capturer: CameraVideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null

    private lateinit var peer: String
    private lateinit var callId: String
    private var video = false
    private var isCaller = false
    private var started = false
    private var ended = false
    private var muted = false
    private var speakerOn = false

    // ICE đến trước khi đặt xong remote description thì giữ lại
    private var remoteDescriptionSet = false
    private val pendingCandidates = mutableListOf<IceCandidate>()

    private val handler = Handler(Looper.getMainLooper())
    private var connectedAt = 0L
    private val timerTick = object : Runnable {
        override fun run() {
            val sec = (SystemClock.elapsedRealtime() - connectedAt) / 1000
            tvStatus.text = String.format("%d:%02d", sec / 60, sec % 60)
            handler.postDelayed(this, 1000)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.all { it }) {
                startCall()
            } else {
                Toast.makeText(this, "Cần quyền micro${if (video) " và camera" else ""} để gọi", Toast.LENGTH_SHORT).show()
                hangUp()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.call)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        peer = intent.getStringExtra(EXTRA_PEER).orEmpty()
        video = intent.getBooleanExtra(EXTRA_VIDEO, false)
        isCaller = intent.getBooleanExtra(EXTRA_IS_CALLER, false)
        callId = intent.getStringExtra(EXTRA_CALL_ID) ?: UUID.randomUUID().toString()
        if (peer.isEmpty()) {
            finish()
            return
        }

        localView = findViewById(R.id.localView)
        remoteView = findViewById(R.id.remoteView)
        tvStatus = findViewById(R.id.tvStatus)
        layoutInfo = findViewById(R.id.layoutInfo)
        btnMute = findViewById(R.id.btnMute)
        btnSpeaker = findViewById(R.id.btnSpeaker)
        findViewById<TextView>(R.id.tvPeer).text = peer
        val img = findViewById<ImageView>(R.id.imgPeer)
        img.clipToOutline = true
        AvatarLoader.load(img, peer, SocketManager.avatarVersionOf(peer))
        if (!video) {
            localView.visibility = View.GONE
            remoteView.visibility = View.GONE
        }

        findViewById<ImageButton>(R.id.btnEndCall).setOnClickListener { hangUp() }
        btnMute.setOnClickListener { toggleMute() }
        btnSpeaker.setOnClickListener { setSpeaker(!speakerOn) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = hangUp()
        })

        CallManager.setListener(callId, this)

        val needed = if (video) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        else arrayOf(Manifest.permission.RECORD_AUDIO)
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startCall() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun startCall() {
        if (isCaller && !SocketManager.isConnected()) {
            Toast.makeText(this, "Đang mất kết nối server, chưa gọi được", Toast.LENGTH_SHORT).show()
            finishCall()
            return
        }
        started = true
        setupAudio()
        setupWebRtc()
        createPeerConnection()

        if (isCaller) {
            showStatus("Đang gọi...")
            CallManager.invite(callId, peer, video)
        } else {
            showStatus("Đang kết nối...")
            if (!CallManager.accept(callId)) {
                Toast.makeText(this, "Mất kết nối server", Toast.LENGTH_SHORT).show()
                finishCall()
                return
            }
            handler.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
        }
    }

    // Đã nghe máy mà quá lâu chưa kết nối được (vd. cuộc gọi đã bị huỷ, mạng chặn) thì dừng
    private val connectTimeout = Runnable {
        if (connectedAt == 0L) {
            Toast.makeText(this, "Không kết nối được tới máy bên kia", Toast.LENGTH_SHORT).show()
            hangUp()
        }
    }

    // ================= TÍN HIỆU TỪ SERVER =================

    override fun onRinging(online: Boolean) {
        showStatus(if (online) "Đang đổ chuông..." else "Đang gọi... (người kia chưa mở app)")
    }

    override fun onAccepted() {
        showStatus("Đang kết nối...")
        handler.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
        makeOffer()
    }

    override fun onSignal(data: JSONObject) {
        val pc = peerConnection ?: return
        when (data.optString("type")) {
            "offer" -> {
                val offer = SessionDescription(SessionDescription.Type.OFFER, data.optString("sdp"))
                pc.setRemoteDescription(sdpObserver(onSet = {
                    runOnUiThread {
                        onRemoteDescriptionSet()
                        makeAnswer()
                    }
                }), offer)
            }
            "answer" -> {
                val answer = SessionDescription(SessionDescription.Type.ANSWER, data.optString("sdp"))
                pc.setRemoteDescription(sdpObserver(onSet = { runOnUiThread { onRemoteDescriptionSet() } }), answer)
            }
            "candidate" -> {
                val candidate = IceCandidate(
                    data.optString("sdpMid"), data.optInt("sdpMLineIndex"), data.optString("candidate")
                )
                if (remoteDescriptionSet) pc.addIceCandidate(candidate) else pendingCandidates.add(candidate)
            }
        }
    }

    override fun onEnded(reason: String) {
        if (ended) return
        Toast.makeText(this, CallManager.endMessage(reason), Toast.LENGTH_SHORT).show()
        finishCall()
    }

    private fun onRemoteDescriptionSet() {
        remoteDescriptionSet = true
        pendingCandidates.forEach { peerConnection?.addIceCandidate(it) }
        pendingCandidates.clear()
    }

    // ================= WEBRTC =================

    private fun setupWebRtc() {
        val egl = EglBase.create()
        eglBase = egl

        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext)
                .createInitializationOptions()
        )
        val f = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        factory = f
        audioSource = f.createAudioSource(MediaConstraints())

        if (!video) return

        localView.init(egl.eglBaseContext, null)
        localView.setMirror(true)
        localView.setZOrderMediaOverlay(true) // khung nhỏ nằm trên khung lớn
        remoteView.init(egl.eglBaseContext, null)

        // Camera (ưu tiên camera trước)
        val enumerator = Camera2Enumerator(this)
        val cameraName = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
            ?: enumerator.deviceNames.firstOrNull()
        if (cameraName == null) {
            Toast.makeText(this, "Máy không có camera, chỉ gọi tiếng", Toast.LENGTH_SHORT).show()
            return
        }
        val cam = enumerator.createCapturer(cameraName, null)
        capturer = cam
        val helper = SurfaceTextureHelper.create("CaptureThread", egl.eglBaseContext)
        textureHelper = helper
        val source = f.createVideoSource(false)
        videoSource = source
        cam.initialize(helper, applicationContext, source.capturerObserver)
        cam.startCapture(640, 480, 30)
    }

    private fun createPeerConnection() {
        val f = factory ?: return
        // Máy tính chạy server cũng là trạm chuyển tiếp (TURN, xem server/turn.js).
        // 2 máy nối thẳng được thì WebRTC tự đi thẳng; không được (máy ảo, điện thoại phát
        // hotspot...) thì tiếng/hình đi vòng qua máy tính.
        val host = android.net.Uri.parse(SocketManager.SERVER_URL).host ?: ""
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:$host:3478").createIceServer(),
            PeerConnection.IceServer.builder("turn:$host:3478?transport=udp")
                .setUsername("hellohau")
                .setPassword("hellohau-lan")
                .createIceServer()
        )
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }

        peerConnection = f.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                CallManager.signal(callId, JSONObject().apply {
                    put("type", "candidate")
                    put("sdpMid", candidate.sdpMid)
                    put("sdpMLineIndex", candidate.sdpMLineIndex)
                    put("candidate", candidate.sdp)
                })
            }

            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track()
                if (track is VideoTrack) runOnUiThread { if (!isDestroyed) track.addSink(remoteView) }
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                runOnUiThread {
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED -> onConnected()
                        PeerConnection.IceConnectionState.DISCONNECTED -> showStatus("Mất kết nối, đang thử lại...")
                        PeerConnection.IceConnectionState.FAILED -> {
                            Toast.makeText(this@CallActivity, "Không kết nối được tới máy bên kia", Toast.LENGTH_SHORT).show()
                            hangUp()
                        }
                        else -> Unit
                    }
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        })

        val pc = peerConnection ?: return
        audioTrack = f.createAudioTrack("audio0", audioSource).also { pc.addTrack(it, listOf("stream0")) }
        videoSource?.let { source ->
            val videoTrack = f.createVideoTrack("video0", source)
            videoTrack.addSink(localView)
            pc.addTrack(videoTrack, listOf("stream0"))
        }
    }

    private fun onConnected() {
        if (connectedAt != 0L) {
            // Kết nối lại sau khi chập chờn
            handler.removeCallbacks(timerTick)
        } else {
            connectedAt = SystemClock.elapsedRealtime()
        }
        if (video) layoutInfo.visibility = View.GONE
        handler.post(timerTick)
    }

    private fun makeOffer() {
        val pc = peerConnection ?: return
        pc.createOffer(sdpObserver(onCreated = { offer ->
            pc.setLocalDescription(sdpObserver(onSet = {
                CallManager.signal(callId, JSONObject().put("type", "offer").put("sdp", offer.description))
            }), offer)
        }), MediaConstraints())
    }

    private fun makeAnswer() {
        val pc = peerConnection ?: return
        pc.createAnswer(sdpObserver(onCreated = { answer ->
            pc.setLocalDescription(sdpObserver(onSet = {
                CallManager.signal(callId, JSONObject().put("type", "answer").put("sdp", answer.description))
            }), answer)
        }), MediaConstraints())
    }

    private fun sdpObserver(
        onCreated: (SessionDescription) -> Unit = {},
        onSet: () -> Unit = {}
    ) = object : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) = onCreated(sdp)
        override fun onSetSuccess() = onSet()
        override fun onCreateFailure(error: String?) = showStatus("Lỗi tạo kết nối: $error")
        override fun onSetFailure(error: String?) = showStatus("Lỗi tạo kết nối: $error")
    }

    // ================= NÚT BẤM =================

    private fun toggleMute() {
        muted = !muted
        audioTrack?.setEnabled(!muted)
        btnMute.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (muted) 0xFFFFFFFF.toInt() else 0x55FFFFFF
        )
        btnMute.setColorFilter(if (muted) 0xFF1F2933.toInt() else 0xFFFFFFFF.toInt())
    }

    private fun hangUp() {
        // Người nghe chưa kịp vào cuộc gọi thì coi như từ chối
        if (!isCaller && !started) CallManager.reject(callId) else CallManager.end(callId)
        finishCall()
    }

    private fun finishCall() {
        ended = true
        finish()
    }

    private fun showStatus(text: String) {
        runOnUiThread { if (connectedAt == 0L) tvStatus.text = text }
    }

    // ================= LOA =================

    // Gọi video mặc định bật loa ngoài, gọi thoại mặc định nghe bằng loa trong
    private fun setupAudio() {
        val audio = getSystemService(AudioManager::class.java)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeaker(video)
    }

    private fun setSpeaker(on: Boolean) {
        speakerOn = on
        val audio = getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val type = if (on) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            val device = audio.availableCommunicationDevices.firstOrNull { it.type == type }
            if (device != null) audio.setCommunicationDevice(device) else audio.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = on
        }
        btnSpeaker.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (on) 0xFFFFFFFF.toInt() else 0x55FFFFFF
        )
        btnSpeaker.setColorFilter(if (on) 0xFF1F2933.toInt() else 0xFFFFFFFF.toInt())
    }

    private fun resetAudio() {
        val audio = getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audio.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = false
        }
        audio.mode = AudioManager.MODE_NORMAL
    }

    override fun onDestroy() {
        handler.removeCallbacks(timerTick)
        handler.removeCallbacks(connectTimeout)
        CallManager.clearListener(this)
        // Thoát màn hình mà chưa kết thúc (vd. bị hệ thống đóng): báo server dừng cuộc gọi
        if (started && !ended) CallManager.end(callId)
        if (started) {
            peerConnection?.dispose()
            try {
                capturer?.stopCapture()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            capturer?.dispose()
            videoSource?.dispose()
            audioSource?.dispose()
            textureHelper?.dispose()
            if (video) {
                localView.release()
                remoteView.release()
            }
            factory?.dispose()
            eglBase?.release()
            resetAudio()
        }
        super.onDestroy()
    }
}
