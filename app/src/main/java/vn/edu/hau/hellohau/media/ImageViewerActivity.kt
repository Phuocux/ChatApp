package vn.edu.hau.hellohau.media

import android.content.ContentValues
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import vn.edu.hau.hellohau.R
import vn.edu.hau.hellohau.socket.MediaLoader
import java.io.File
import kotlin.concurrent.thread

/** Xem ảnh / GIF toàn màn hình: phóng to bằng 2 ngón, chạm 2 lần để zoom, lưu ảnh về máy. */
class ImageViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_REF = "ref"       // đường dẫn trên máy hoặc tên file trên server
        const val EXTRA_TITLE = "title"   // tên người gửi
        const val EXTRA_SUBTITLE = "subtitle" // thời gian gửi
        private const val MAX_SIZE = 2048
    }

    private var loadedFile: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_image_viewer)

        val topBar = findViewById<View>(R.id.layoutViewerTop)
        ViewCompat.setOnApplyWindowInsetsListener(topBar) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(v.paddingLeft, bars.top, v.paddingRight, v.paddingBottom)
            insets
        }

        val ref = intent.getStringExtra(EXTRA_REF) ?: return finish()
        findViewById<TextView>(R.id.tvViewerTitle).text = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        findViewById<TextView>(R.id.tvViewerSubtitle).text = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()
        findViewById<ImageButton>(R.id.btnViewerBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnViewerSave).setOnClickListener { saveToGallery() }

        val image = findViewById<ZoomImageView>(R.id.ivZoom)
        val progress = findViewById<ProgressBar>(R.id.progressViewer)
        // Chạm 1 lần: ẩn / hiện thanh trên cùng
        image.onSingleTap = {
            topBar.animate().alpha(if (topBar.alpha > 0.5f) 0f else 1f).setDuration(150).start()
        }

        MediaLoader.fetch(this, ref) { file ->
            if (file == null) {
                progress.visibility = View.GONE
                Toast.makeText(this, "Không tải được ảnh", Toast.LENGTH_SHORT).show()
                return@fetch
            }
            loadedFile = file
            thread {
                val drawable = try { decode(file) } catch (e: Exception) { null }
                runOnUiThread {
                    progress.visibility = View.GONE
                    if (drawable == null) {
                        Toast.makeText(this, "Không mở được ảnh", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    image.setImageDrawable(drawable)
                    if (Build.VERSION.SDK_INT >= 28 && drawable is AnimatedImageDrawable) drawable.start()
                }
            }
        }
    }

    private fun decode(file: File): Drawable? {
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > MAX_SIZE) decoder.setTargetSampleSize((longest + MAX_SIZE - 1) / MAX_SIZE)
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIZE) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        return BitmapDrawable(resources, bitmap)
    }

    /** Lưu ảnh vào thư mục Pictures/HelloHAU (Android 10 trở lên). */
    private fun saveToGallery() {
        val file = loadedFile
        if (file == null) {
            Toast.makeText(this, "Ảnh chưa tải xong", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, "Chỉ lưu được ảnh trên Android 10 trở lên", Toast.LENGTH_SHORT).show()
            return
        }
        val ext = file.extension.lowercase().ifEmpty { "jpg" }
        val mime = when (ext) {
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            else -> "image/jpeg"
        }
        thread {
            val ok = try {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "HelloHAU_${System.currentTimeMillis()}.$ext")
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/HelloHAU")
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException()
                contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                true
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                Toast.makeText(this, if (ok) "Đã lưu ảnh vào thư viện" else "Không lưu được ảnh", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
