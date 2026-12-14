package vn.edu.hau.hellohau

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import vn.edu.hau.hellohau.socket.AvatarLoader
import vn.edu.hau.hellohau.socket.CallManager
import vn.edu.hau.hellohau.socket.SocketManager

/** Màn hình cuộc gọi đến: đổ chuông, bấm Nghe hoặc Từ chối. */
class IncomingCallActivity : AppCompatActivity(), CallManager.Listener {

    companion object {
        const val EXTRA_CALL_ID = "CALL_ID"
        const val EXTRA_FROM = "FROM"
        const val EXTRA_VIDEO = "VIDEO"
    }

    private lateinit var callId: String
    private lateinit var from: String
    private var video = false
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var answered = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.all { it }) {
                answer()
            } else {
                Toast.makeText(this, "Cần quyền micro${if (video) " và camera" else ""} để nghe máy", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_incoming_call)

        callId = intent.getStringExtra(EXTRA_CALL_ID).orEmpty()
        from = intent.getStringExtra(EXTRA_FROM).orEmpty()
        video = intent.getBooleanExtra(EXTRA_VIDEO, false)
        // Cuộc gọi đã kết thúc trước khi màn hình kịp mở
        if (CallManager.incoming?.callId != callId) {
            finish()
            return
        }

        findViewById<TextView>(R.id.tvCaller).text = from
        findViewById<TextView>(R.id.tvCallType).text =
            if (video) "Cuộc gọi video đến..." else "Cuộc gọi thoại đến..."
        val img = findViewById<ImageView>(R.id.imgCaller)
        img.clipToOutline = true
        AvatarLoader.load(img, from, SocketManager.avatarVersionOf(from))

        findViewById<ImageButton>(R.id.btnAccept).setOnClickListener { requestAndAnswer() }
        findViewById<ImageButton>(R.id.btnDecline).setOnClickListener { decline() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = decline()
        })

        CallManager.setListener(callId, this)
        startRinging()
    }

    private fun requestAndAnswer() {
        val needed = if (video) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        else arrayOf(Manifest.permission.RECORD_AUDIO)
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) answer() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun answer() {
        if (answered) return
        if (!SocketManager.isConnected()) {
            Toast.makeText(this, "Mất kết nối server", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        // Báo "nghe máy" lên server do CallActivity làm, sau khi đã sẵn sàng nhận tín hiệu
        CallManager.takeIncoming(callId)
        answered = true
        startActivity(Intent(this, CallActivity::class.java).apply {
            putExtra(CallActivity.EXTRA_PEER, from)
            putExtra(CallActivity.EXTRA_VIDEO, video)
            putExtra(CallActivity.EXTRA_CALL_ID, callId)
            putExtra(CallActivity.EXTRA_IS_CALLER, false)
        })
        finish()
    }

    private fun decline() {
        if (!answered) CallManager.reject(callId)
        finish()
    }

    override fun onEnded(reason: String) {
        if (answered) return
        Toast.makeText(this, if (reason == "taken") CallManager.endMessage(reason) else "Cuộc gọi nhỡ từ $from", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun startRinging() {
        try {
            ringtone = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
            if (Build.VERSION.SDK_INT >= 28) ringtone?.isLooping = true
            ringtone?.play()
        } catch (e: Exception) {
            ringtone = null
        }
        vibrator = if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        }
        vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 800), 0))
    }

    override fun onDestroy() {
        ringtone?.stop()
        vibrator?.cancel()
        CallManager.clearListener(this)
        super.onDestroy()
    }
}
