package vn.edu.hau.hellohau.socket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Hiện ảnh/GIF trong tin nhắn.
 * ref là đường dẫn file trên máy (tin đang chờ gửi) hoặc tên file trên server (GET /uploads/<tên>).
 * Ảnh tải về được lưu trong bộ nhớ đệm của app, nên lần sau và lúc mất mạng vẫn xem được.
 * GIF động chạy được từ Android 9 trở lên; máy cũ hơn chỉ hiện khung hình đầu.
 */
object MediaLoader {

    private const val MAX_SIZE = 1024 // cạnh dài tối đa khi giải mã, đủ cho khung chat

    private val bitmaps = LruCache<String, Bitmap>(30)
    private val executor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun load(view: ImageView, ref: String) {
        view.tag = ref
        val cached = bitmaps.get(ref)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageDrawable(null)
        val context = view.context.applicationContext

        executor.execute {
            val file = localFile(context, ref) ?: return@execute
            val drawable = try {
                decode(context, file)
            } catch (e: Exception) {
                null
            } ?: return@execute
            if (drawable is BitmapDrawable) bitmaps.put(ref, drawable.bitmap)
            mainHandler.post {
                if (view.tag != ref) return@post
                view.setImageDrawable(drawable)
                if (Build.VERSION.SDK_INT >= 28 && drawable is AnimatedImageDrawable) drawable.start()
            }
        }
    }

    /** Thư mục đệm cho ảnh đã tải từ server. */
    fun cacheFile(context: Context, serverName: String): File =
        File(File(context.cacheDir, "media").apply { mkdirs() }, serverName)

    private fun localFile(context: Context, ref: String): File? {
        if (ref.startsWith("/")) return File(ref).takeIf { it.exists() }
        val file = cacheFile(context, ref)
        if (file.exists()) return file
        return try {
            SocketManager.loadServerUrl(context)
            val conn = URL("${SocketManager.SERVER_URL}/uploads/$ref").openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 20000
            if (conn.responseCode != 200) {
                conn.disconnect()
                return null
            }
            val tmp = File(file.path + ".part")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            conn.disconnect()
            tmp.renameTo(file)
            file
        } catch (e: Exception) {
            null
        }
    }

    private fun decode(context: Context, file: File): Drawable? {
        if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder giải mã được cả GIF/WebP động (AnimatedImageDrawable)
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
        return BitmapDrawable(context.resources, bitmap)
    }
}
