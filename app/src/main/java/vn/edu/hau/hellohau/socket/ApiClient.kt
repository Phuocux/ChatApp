package vn.edu.hau.hellohau.socket

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Gọi API đăng ký / đăng nhập trên server máy tính (xem server/server.js). */
object ApiClient {

    data class AuthResult(
        val ok: Boolean,
        val username: String? = null,
        val token: String? = null,
        val error: String? = null
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    fun register(username: String, password: String, callback: (AuthResult) -> Unit) =
        post("/api/register", username, password, callback)

    fun login(username: String, password: String, callback: (AuthResult) -> Unit) =
        post("/api/login", username, password, callback)

    /** Thử kết nối tới server ở địa chỉ url (trang chủ của server trả về "HelloHAU ..."). */
    fun checkServer(url: String, callback: (Boolean) -> Unit) {
        thread {
            val ok = try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 4000
                conn.readTimeout = 4000
                val body = if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else ""
                conn.disconnect()
                body.contains("HelloHAU")
            } catch (e: Exception) {
                false
            }
            mainHandler.post { callback(ok) }
        }
    }

    /** Tải ảnh/GIF trong tin nhắn lên server (chạy trên thread nền). Trả về tên file, null nếu lỗi. */
    fun uploadImageBlocking(token: String, file: File): String? = try {
        val bytes = file.readBytes()
        val conn = URL(SocketManager.SERVER_URL + "/api/upload").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 5000
        conn.readTimeout = 30000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/octet-stream")
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setFixedLengthStreamingMode(bytes.size)
        conn.outputStream.use { it.write(bytes) }
        val ok = conn.responseCode == 200
        val text = (if (ok) conn.inputStream else conn.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        if (ok) JSONObject(text).optString("fileName").ifEmpty { null } else null
    } catch (e: Exception) {
        null
    }

    /**
     * Kết quả tải file: fileName = tên file trên server nếu thành công.
     * rejected = true nếu server từ chối (file quá lớn, sai loại) — gửi lại cũng không được.
     */
    data class FileUploadResult(val fileName: String?, val rejected: Boolean = false, val error: String? = null)

    /** Tải ảnh / video / tệp lên server (chạy trên thread nền). originalName: tên file gốc để server biết loại file. */
    fun uploadFileBlocking(token: String, file: File, originalName: String): FileUploadResult = try {
        val conn = URL(SocketManager.SERVER_URL + "/api/upload").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 5000
        conn.readTimeout = 120000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/octet-stream")
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("X-File-Name", java.net.URLEncoder.encode(originalName, "UTF-8").replace("+", "%20"))
        conn.setFixedLengthStreamingMode(file.length())
        conn.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
        val status = conn.responseCode
        val text = (if (status == 200) conn.inputStream else conn.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        val json = if (text.isNotEmpty()) JSONObject(text) else JSONObject()
        when {
            status == 200 -> FileUploadResult(json.optString("fileName").ifEmpty { null })
            status in 400..499 && status != 401 -> FileUploadResult(null, true, json.optString("error").ifEmpty { null })
            else -> FileUploadResult(null)
        }
    } catch (e: Exception) {
        FileUploadResult(null)
    }

    data class UploadResult(val ok: Boolean, val avatarVersion: Long = 0L, val error: String? = null)

    /** Tải ảnh đại diện (JPEG) lên server để người khác xem được. */
    fun uploadAvatar(token: String, jpeg: ByteArray, callback: (UploadResult) -> Unit) {
        thread {
            val result = try {
                val conn = URL(SocketManager.SERVER_URL + "/api/avatar").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 5000
                conn.readTimeout = 15000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "image/jpeg")
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setFixedLengthStreamingMode(jpeg.size)
                conn.outputStream.use { it.write(jpeg) }

                val status = conn.responseCode
                val stream = if (status < 400) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                conn.disconnect()
                val json = if (text.isNotEmpty()) JSONObject(text) else JSONObject()
                UploadResult(
                    ok = json.optBoolean("ok", false),
                    avatarVersion = json.optLong("avatarVersion", 0L),
                    error = json.optString("error").ifEmpty { null }
                )
            } catch (e: Exception) {
                UploadResult(ok = false, error = "Không kết nối được server ${SocketManager.SERVER_URL}")
            }
            mainHandler.post { callback(result) }
        }
    }

    private fun post(path: String, username: String, password: String, callback: (AuthResult) -> Unit) {
        thread {
            val result = try {
                val conn = URL(SocketManager.SERVER_URL + path).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")

                val body = JSONObject().put("username", username).put("password", password)
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

                val status = conn.responseCode
                val stream = if (status < 400) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                conn.disconnect()

                val json = if (text.isNotEmpty()) JSONObject(text) else JSONObject()
                AuthResult(
                    ok = json.optBoolean("ok", false),
                    username = json.optString("username").ifEmpty { null },
                    token = json.optString("token").ifEmpty { null },
                    error = json.optString("error").ifEmpty { null }
                )
            } catch (e: Exception) {
                AuthResult(ok = false, error = "Không kết nối được server ${SocketManager.SERVER_URL}")
            }
            mainHandler.post { callback(result) }
        }
    }
}
