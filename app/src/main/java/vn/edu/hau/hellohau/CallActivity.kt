package vn.edu.hau.hellohau

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.webrtc.*

class CallActivity : AppCompatActivity() {

    private val permissions = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    private lateinit var localView: SurfaceViewRenderer
    private lateinit var remoteView: SurfaceViewRenderer
    private lateinit var tvStatus: TextView

    private lateinit var eglBase: EglBase
    private lateinit var factory: PeerConnectionFactory
    private lateinit var peerConnection: PeerConnection
    private lateinit var capturer: CameraVideoCapturer
    private lateinit var textureHelper: SurfaceTextureHelper
    private lateinit var videoSource: VideoSource
    private lateinit var audioSource: AudioSource
    private lateinit var signaling: SignalingClient

    private var isCaller = false
    private var started = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.all { it }) {
                startCall()
            } else {
                Toast.makeText(this, "Cần quyền camera và micro", Toast.LENGTH_SHORT).show()
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.call)

        localView = findViewById(R.id.localView)
        remoteView = findViewById(R.id.remoteView)
        tvStatus = findViewById(R.id.tvStatus)
        findViewById<Button>(R.id.btnEndCall).setOnClickListener { finish() }

        val granted = permissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        if (granted) startCall() else permissionLauncher.launch(permissions)
    }

    private fun startCall() {
        val roomId = intent.getStringExtra("ROOM_ID")
        if (roomId.isNullOrEmpty()) {
            finish()
            return
        }
        isCaller = intent.getBooleanExtra("IS_CALLER", false)
        started = true

        setupAudio()
        setupWebRtc()

        signaling = SignalingClient(roomId, isCaller) { message -> showStatus(message) }
        createPeerConnection()

        if (isCaller) makeOffer() else waitForCall()
    }

    private fun setupWebRtc() {
        eglBase = EglBase.create()

        localView.init(eglBase.eglBaseContext, null)
        localView.setMirror(true)
        localView.setZOrderMediaOverlay(true) // khung nhỏ nằm trên khung lớn
        remoteView.init(eglBase.eglBaseContext, null)

        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext)
                .createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()

        // Camera (ưu tiên camera trước)
        val enumerator = Camera2Enumerator(this)
        val cameraName = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
            ?: enumerator.deviceNames.first()
        capturer = enumerator.createCapturer(cameraName, null)

        textureHelper = SurfaceTextureHelper.create("CaptureThread", eglBase.eglBaseContext)
        videoSource = factory.createVideoSource(false)
        capturer.initialize(textureHelper, applicationContext, videoSource.capturerObserver)
        capturer.startCapture(640, 480, 30)

        audioSource = factory.createAudioSource(MediaConstraints())
    }

    private fun createPeerConnection() {
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }

        peerConnection = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                signaling.sendCandidate(candidate)
            }

            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track()
                if (track is VideoTrack) track.addSink(remoteView)
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED -> showStatus("Đã kết nối")
                    PeerConnection.IceConnectionState.DISCONNECTED -> showStatus("Mất kết nối...")
                    PeerConnection.IceConnectionState.FAILED -> showStatus("Kết nối thất bại")
                    else -> Unit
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
        })!!

        val videoTrack = factory.createVideoTrack("video0", videoSource)
        videoTrack.addSink(localView)
        val audioTrack = factory.createAudioTrack("audio0", audioSource)

        peerConnection.addTrack(videoTrack, listOf("stream0"))
        peerConnection.addTrack(audioTrack, listOf("stream0"))
    }

    // Người gọi: tạo offer -> gửi đi -> chờ answer
    private fun makeOffer() {
        showStatus("Đang gọi...")
        peerConnection.createOffer(sdpObserver(onCreated = { offer ->
            peerConnection.setLocalDescription(sdpObserver(onSet = {
                signaling.sendOffer(
                    offer.description,
                    onAnswer = { sdp ->
                        val answer = SessionDescription(SessionDescription.Type.ANSWER, sdp)
                        peerConnection.setRemoteDescription(sdpObserver(onSet = {
                            runOnUiThread { listenRemoteCandidates() }
                        }), answer)
                    },
                    onEnded = { remoteEnded() }
                )
            }), offer)
        }), MediaConstraints())
    }

    // Người nghe: chờ offer -> tạo answer -> gửi lại
    private fun waitForCall() {
        showStatus("Đang chờ cuộc gọi...")
        signaling.waitForOffer(
            onOffer = { sdp ->
                val offer = SessionDescription(SessionDescription.Type.OFFER, sdp)
                peerConnection.setRemoteDescription(sdpObserver(onSet = {
                    runOnUiThread {
                        listenRemoteCandidates()
                        makeAnswer()
                    }
                }), offer)
            },
            onEnded = { remoteEnded() }
        )
    }

    private fun makeAnswer() {
        peerConnection.createAnswer(sdpObserver(onCreated = { answer ->
            peerConnection.setLocalDescription(sdpObserver(onSet = {
                signaling.sendAnswer(answer.description)
            }), answer)
        }), MediaConstraints())
    }

    private fun listenRemoteCandidates() {
        if (isFinishing || isDestroyed) return
        signaling.listenCandidates { peerConnection.addIceCandidate(it) }
    }

    private fun sdpObserver(
        onCreated: (SessionDescription) -> Unit = {},
        onSet: () -> Unit = {}
    ) = object : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) = onCreated(sdp)
        override fun onSetSuccess() = onSet()
        override fun onCreateFailure(error: String?) = showStatus("Lỗi tạo SDP: $error")
        override fun onSetFailure(error: String?) = showStatus("Lỗi đặt SDP: $error")
    }

    private fun showStatus(text: String) {
        runOnUiThread { tvStatus.text = text }
    }

    private fun remoteEnded() {
        Toast.makeText(this, "Cuộc gọi đã kết thúc", Toast.LENGTH_SHORT).show()
        finish()
    }

    // Bật loa ngoài trong lúc gọi
    private fun setupAudio() {
        val audio = getSystemService(AudioManager::class.java)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audio.availableCommunicationDevices
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { audio.setCommunicationDevice(it) }
        } else {
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = true
        }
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
        if (started) {
            signaling.stopListening()
            signaling.endCall()

            peerConnection.dispose()
            capturer.stopCapture()
            capturer.dispose()
            videoSource.dispose()
            audioSource.dispose()
            textureHelper.dispose()
            localView.release()
            remoteView.release()
            factory.dispose()
            eglBase.release()
            resetAudio()
        }
        super.onDestroy()
    }
}
