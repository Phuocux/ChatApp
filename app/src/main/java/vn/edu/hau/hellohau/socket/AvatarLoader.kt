package vn.edu.hau.hellohau.socket

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import vn.edu.hau.hellohau.R
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Hiện ảnh đại diện của một người dùng, tải từ server (GET /avatars/<tên>).
 * Ảnh được lưu trong bộ nhớ đệm của app theo phiên bản, nên mất mạng vẫn xem được ảnh đã tải.
 */
object AvatarLoader {

    private val memory = LruCache<String, Bitmap>(50)
    private val executor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** version = 0 nghĩa là người đó chưa có ảnh: hiện ảnh mặc định. */
    fun load(view: ImageView, username: String, version: Long) {
        SocketManager.loadServerUrl(view.context)
        val key = "$username@$version"
        view.tag = key
        if (username.isEmpty() || version <= 0L) {
            view.setImageResource(R.drawable.avatar)
            return
        }
        memory.get(key)?.let {
            view.setImageBitmap(it)
            return
        }
        view.setImageResource(R.drawable.avatar)

        val dir = File(view.context.applicationContext.cacheDir, "avatars").apply { mkdirs() }
        executor.execute {
            val bitmap = loadFromDisk(dir, username, version) ?: download(dir, username, version)
            if (bitmap != null) {
                memory.put(key, bitmap)
                mainHandler.post { if (view.tag == key) view.setImageBitmap(bitmap) }
            }
        }
    }

    /** Ghi ảnh vừa chọn vào bộ nhớ đệm để hiện ngay, không cần tải lại từ server. */
    fun putLocal(cacheDir: File, username: String, version: Long, jpeg: ByteArray) {
        val dir = File(cacheDir, "avatars").apply { mkdirs() }
        removeOldVersions(dir, username)
        File(dir, fileName(username, version)).writeBytes(jpeg)
    }

    private fun loadFromDisk(dir: File, username: String, version: Long): Bitmap? {
        val file = File(dir, fileName(username, version))
        return if (file.exists()) decode(file.readBytes()) else null
    }

    private fun download(dir: File, username: String, version: Long): Bitmap? = try {
        val name = URLEncoder.encode(username, "UTF-8").replace("+", "%20")
        val conn = URL("${SocketManager.SERVER_URL}/avatars/$name?v=$version").openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 10000
        val bytes = if (conn.responseCode == 200) conn.inputStream.use { it.readBytes() } else null
        conn.disconnect()
        bytes?.let {
            removeOldVersions(dir, username)
            File(dir, fileName(username, version)).writeBytes(it)
            decode(it)
        }
    } catch (e: Exception) {
        null
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        // Thu nhỏ ảnh lớn cho nhẹ bộ nhớ (ảnh đại diện chỉ hiện cỡ nhỏ)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 256 && bounds.outHeight / (sample * 2) >= 256) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun prefix(username: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(username.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun fileName(username: String, version: Long) = "${prefix(username)}_$version.jpg"

    private fun removeOldVersions(dir: File, username: String) {
        val p = prefix(username) + "_"
        dir.listFiles()?.filter { it.name.startsWith(p) }?.forEach { it.delete() }
    }
}
