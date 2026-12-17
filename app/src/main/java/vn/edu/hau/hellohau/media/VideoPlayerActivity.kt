package vn.edu.hau.hellohau.media

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import vn.edu.hau.hellohau.R
import vn.edu.hau.hellohau.socket.MediaLoader
import java.io.File

/** Xem video trong app: phát trực tiếp từ server (tua được), hoặc từ file trên máy nếu đã có. */
class VideoPlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_REF = "ref"
        const val EXTRA_TITLE = "title"
    }

    private var position = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_video_player)

        val topBar = findViewById<View>(R.id.layoutVideoTop)
        ViewCompat.setOnApplyWindowInsetsListener(topBar) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(v.paddingLeft, bars.top, v.paddingRight, v.paddingBottom)
            insets
        }
        findViewById<ImageButton>(R.id.btnVideoBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.tvVideoTitle).text = intent.getStringExtra(EXTRA_TITLE).orEmpty()

        val ref = intent.getStringExtra(EXTRA_REF) ?: return finish()
        val videoView = findViewById<VideoView>(R.id.videoView)
        val progress = findViewById<ProgressBar>(R.id.progressVideo)
        position = savedInstanceState?.getInt("pos") ?: 0

        val cached = MediaLoader.cacheFile(this, ref.substringAfterLast('/'))
        val uri = when {
            ref.startsWith("/") -> Uri.fromFile(File(ref))
            cached.exists() -> Uri.fromFile(cached)
            else -> Uri.parse(MediaLoader.urlOf(this, ref))
        }
        val controller = MediaController(this)
        controller.setAnchorView(videoView)
        videoView.setMediaController(controller)
        videoView.setVideoURI(uri)
        videoView.setOnPreparedListener {
            progress.visibility = View.GONE
            if (position > 0) videoView.seekTo(position)
            videoView.start()
            controller.show(3000)
        }
        videoView.setOnErrorListener { _, _, _ ->
            progress.visibility = View.GONE
            Toast.makeText(this, "Không phát được video này", Toast.LENGTH_SHORT).show()
            true
        }
    }

    override fun onPause() {
        val videoView = findViewById<VideoView>(R.id.videoView)
        position = videoView.currentPosition
        videoView.pause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("pos", position)
    }
}
