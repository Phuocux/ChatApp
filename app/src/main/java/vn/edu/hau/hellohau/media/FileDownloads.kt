package vn.edu.hau.hellohau.media

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import vn.edu.hau.hellohau.socket.MediaLoader
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Tải tệp trong cuộc trò chuyện xuống máy, vào thư mục Download/HelloHAU (Android 10 trở lên)
 * hoặc thư mục Download riêng của app (Android 9 trở xuống, không cần xin quyền).
 * Nhớ tệp nào đã tải (theo tên file trên server) để lần sau mở thẳng / xoá khỏi máy.
 */
object FileDownloads {

    const val FOLDER = "HelloHAU"
    private const val PREFS = "file_downloads"

    private val executor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Tệp đang tải: tên file trên server -> phần trăm (0..100, -1 nếu chưa biết). */
    private val progress = java.util.concurrent.ConcurrentHashMap<String, Int>()

    data class Saved(val uri: Uri, val path: String)

    fun isDownloading(serverName: String) = progress.containsKey(serverName)
    fun progressOf(serverName: String): Int = progress[serverName] ?: -1

    /** Tệp đã tải xuống máy (null nếu chưa tải, hoặc người dùng đã xoá nó ngoài app). */
    fun saved(context: Context, serverName: String): Saved? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(serverName, null) ?: return null
        val uri = Uri.parse(raw.substringBefore('|'))
        val path = raw.substringAfter('|', "")
        if (!exists(context, uri)) {
            prefs.edit().remove(serverName).apply()
            return null
        }
        return Saved(uri, path)
    }

    private fun exists(context: Context, uri: Uri): Boolean = try {
        if (uri.scheme == "file") File(uri.path ?: "").exists()
        else context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
    } catch (e: Exception) {
        false
    }

    /**
     * Tải tệp xuống máy. onProgress(%) gọi trên main thread khi đang tải; done(kết quả, lỗi) khi xong.
     */
    fun download(
        context: Context, serverName: String, displayName: String,
        onProgress: (Int) -> Unit, done: (Saved?, String?) -> Unit
    ) {
        val app = context.applicationContext
        if (progress.putIfAbsent(serverName, -1) != null) return
        executor.execute {
            var result: Saved? = null
            var error: String? = null
            try {
                result = fetchAndSave(app, serverName, safeName(displayName, serverName)) { pct ->
                    progress[serverName] = pct
                    mainHandler.post { onProgress(pct) }
                }
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(serverName, "${result.uri}|${result.path}").apply()
            } catch (e: Exception) {
                error = "Không tải được tệp: " + (e.message ?: "lỗi mạng")
            } finally {
                progress.remove(serverName)
            }
            mainHandler.post { done(result, error) }
        }
    }

    private fun safeName(name: String, fallback: String) =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { fallback }

    private fun mimeOf(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(File(name).extension.lowercase(Locale.ROOT))
            ?: "application/octet-stream"

    /** Đọc tệp (từ bộ nhớ đệm nếu đã xem, không thì tải từ server) và ghi vào thư mục tải xuống. */
    private fun fetchAndSave(context: Context, serverName: String, name: String, onProgress: (Int) -> Unit): Saved {
        val cached = MediaLoader.cacheFile(context, serverName)
        var conn: HttpURLConnection? = null
        val input: InputStream
        val total: Long
        if (cached.exists()) {
            input = cached.inputStream()
            total = cached.length()
        } else {
            conn = URL(MediaLoader.urlOf(context, serverName)).openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 30000
            if (conn.responseCode != 200) {
                conn.disconnect()
                throw IllegalStateException("server trả về ${conn.responseCode}")
            }
            input = conn.inputStream
            total = conn.contentLengthLong
        }

        fun copy(out: java.io.OutputStream) {
            val buf = ByteArray(64 * 1024)
            var done = 0L
            var lastPct = -1
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                done += n
                if (total > 0) {
                    val pct = (done * 100 / total).toInt()
                    if (pct != lastPct) {
                        lastPct = pct
                        onProgress(pct)
                    }
                }
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mimeOf(name))
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("không tạo được tệp")
                try {
                    resolver.openOutputStream(uri)!!.use { copy(it) }
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                // Máy có thể đổi tên nếu trùng (vd. "bao cao (1).pdf"): đọc lại tên thật
                val realName = resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: name
                return Saved(uri, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/$realName")
            }
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FOLDER).apply { mkdirs() }
            val base = File(name).nameWithoutExtension
            val ext = File(name).extension.let { if (it.isEmpty()) "" else ".$it" }
            var file = File(dir, name)
            var i = 1
            while (file.exists()) file = File(dir, "$base (${i++})$ext")
            try {
                file.outputStream().use { copy(it) }
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            return Saved(Uri.fromFile(file), file.path)
        } finally {
            input.close()
            conn?.disconnect()
        }
    }

    /** Xoá tệp đã tải khỏi máy. */
    fun delete(context: Context, serverName: String): Boolean {
        val s = saved(context, serverName) ?: return true
        val ok = try {
            if (s.uri.scheme == "file") File(s.uri.path ?: "").delete()
            else context.contentResolver.delete(s.uri, null, null) > 0
        } catch (e: Exception) {
            false
        }
        if (ok) context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(serverName).apply()
        return ok
    }

    /** Mở tệp đã tải bằng app có sẵn trên máy. */
    fun openFile(context: Context, s: Saved, name: String) {
        val uri = if (s.uri.scheme == "file") {
            FileProvider.getUriForFile(context, context.packageName + ".fileprovider", File(s.uri.path!!))
        } else s.uri
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeOf(name))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(Intent.createChooser(intent, "Mở bằng"))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "Máy chưa có app mở được tệp này", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Mở thư mục chứa tệp đã tải trong trình quản lý tệp. Không phải máy nào cũng mở thẳng được thư mục,
     * khi đó mở danh sách Tải xuống của máy và báo đường dẫn.
     */
    fun openFolder(context: Context, s: Saved) {
        Toast.makeText(context, "Đã lưu tại: ${s.path}", Toast.LENGTH_LONG).show()
        if (Build.VERSION.SDK_INT >= 29) {
            val folder = Uri.parse(
                "content://com.android.externalstorage.documents/document/primary%3A" +
                    Uri.encode(Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(folder, "vnd.android.document/directory")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                context.startActivity(intent)
                return
            } catch (e: Exception) {
                // thử cách dưới
            }
        }
        try {
            context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
        } catch (e: Exception) {
            // Không có app quản lý tải xuống: chỉ báo đường dẫn ở trên
        }
    }
}
