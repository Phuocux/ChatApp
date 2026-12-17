package vn.edu.hau.hellohau.socket

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.socket.client.IO
import io.socket.client.Socket
import org.json.JSONArray
import org.json.JSONObject
import vn.edu.hau.hellohau.DataBase.ChatDBHelper
import java.net.URISyntaxException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.concurrent.thread
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri

/**
 * Kết nối Socket.IO tới server chạy trên máy tính trong mạng LAN (thư mục server/).
 *
 * - Tài khoản, bạn bè và tin nhắn được lưu trên server.
 * - SQLite trên máy chỉ giữ bản sao tin nhắn để mở app là xem được ngay.
 * - Mỗi lần kết nối, app gửi id tin nhắn cuối cùng đã có, server gửi bù các tin bị lỡ.
 * - Tin gửi đi luôn vào hàng chờ (SQLite) trước, có mạng thì gửi, mất mạng thì gửi khi kết nối lại.
 * - Phiên đăng nhập và danh sách người dùng được lưu lại để mở app khi mất mạng vẫn vào được.
 */
object SocketManager {

    private const val TAG = "SocketManager"
    private const val PREFS = "CHAT_SESSION"

    // IP của máy tính chạy server trong mạng LAN. Đổi nếu IP máy tính thay đổi.
    // Địa chỉ mặc định khi chưa nhập địa chỉ server ở màn hình Đăng nhập (nút góc trên bên trái)
    const val DEFAULT_SERVER_URL = "http://10.42.54.158:3000"
    const val DEFAULT_PORT = 3000

    /** Địa chỉ server đang dùng, vd. "http://192.168.1.5:3000". Đọc từ SharedPreferences. */
    @Volatile
    var SERVER_URL: String = DEFAULT_SERVER_URL
        private set

    /** Đọc địa chỉ server đã lưu. Gọi ở màn hình đầu tiên và trước khi kết nối. */
    fun loadServerUrl(context: Context) {
        SERVER_URL = prefs(context).getString("server_url", null) ?: DEFAULT_SERVER_URL
    }

    /** Lưu địa chỉ server mới và ngắt kết nối cũ (nếu có). */
    fun setServerUrl(context: Context, url: String) {
        prefs(context).edit().putString("server_url", url).apply()
        if (url != SERVER_URL) disconnect()
        SERVER_URL = url
    }

    /**
     * Chuẩn hoá địa chỉ người dùng nhập: "192.168.1.5", "192.168.1.5:3000" hoặc
     * "http://192.168.1.5:3000" đều thành "http://192.168.1.5:3000". Sai định dạng thì trả về null.
     */
    fun normalizeServerUrl(input: String): String? {
        var text = input.trim().removeSuffix("/")
        if (text.isEmpty()) return null
        if (!text.startsWith("http://") && !text.startsWith("https://")) text = "http://$text"
        return try {
            val uri = java.net.URI(text)
            val host = uri.host ?: return null
            if (uri.path.isNotEmpty() && uri.path != "/") return null
            val port = if (uri.port == -1) DEFAULT_PORT else uri.port
            if (port !in 1..65535) return null
            "${uri.scheme}://$host:$port"
        } catch (e: Exception) {
            null
        }
    }

    const val PUBLIC_ROOM_ID = 1L

    data class IncomingMessage(
        val roomType: String,   // "public", "dm" hoặc "group"
        val partner: String,    // với "dm": tên người còn lại trong cuộc trò chuyện
        val senderName: String,
        val message: String,
        val groupId: Long = 0L, // với "group": id nhóm trên server
        val serverId: Long = 0L,
        val messageType: String = "text",
        val isUpdate: Boolean = false // tin cũ vừa bị sửa / thu hồi
    ) {
        /** Khoá cuộc trò chuyện, giống server (xem roomKeyOf trong server.js). */
        fun roomKey(me: String): String = when (roomType) {
            "dm" -> SocketManager.dmKey(me, partner)
            "group" -> "group:$groupId"
            else -> "public"
        }
    }

    fun dmKey(a: String, b: String): String = "dm:" + listOf(a, b).sorted().joinToString(":")

    /** Khoá cuộc trò chuyện của một đích gửi (null = phòng chung, tên người, "#group:<id>"). */
    fun roomKeyOf(target: String?): String = when {
        target.isNullOrEmpty() -> "public"
        target.startsWith(GROUP_PREFIX) -> "group:" + target.removePrefix(GROUP_PREFIX)
        else -> dmKey(username, target)
    }

    /** Tên tài khoản đang đăng nhập. */
    val myName: String get() = username

    data class RemoteGroup(val id: Long, val name: String, val owner: String, val members: List<String>)

    data class GroupInvite(
        val id: Long,
        val groupId: Long,
        val groupName: String,
        val from: String,
        val createdAt: Long,
        val expiresAt: Long
    )

    /** Hàng chờ lưu đích gửi dạng chuỗi: "" = phòng chung, tên người = nhắn riêng, "#group:<id>" = nhóm. */
    private const val GROUP_PREFIX = "#group:"
    fun groupTarget(groupId: Long) = "$GROUP_PREFIX$groupId"

    /** Các nhóm mình đang ở. */
    @Volatile
    var groups: List<RemoteGroup> = emptyList()
        private set

    /** Lời mời vào nhóm còn hạn. */
    @Volatile
    var invites: List<GroupInvite> = emptyList()
        private set

    /** Số thông báo chưa xử lý: lời mời kết bạn + lời mời vào nhóm. */
    fun noticeCount(): Int = users.count { it.friendship == "received_pending" } + invites.size

    data class RemoteUser(
        val username: String,
        val online: Boolean,
        val friendship: String, // "none", "sent_pending", "received_pending", "accepted"
        val avatarVersion: Long, // 0 = chưa có ảnh đại diện
        val lastSeen: Long = 0L  // lần cuối online (mili giây), 0 = chưa biết
    )

    /** Người dùng khác trên server, cập nhật mỗi khi server gửi "users". */
    @Volatile
    var users: List<RemoteUser> = emptyList()
        private set

    /** Phiên bản ảnh đại diện của chính mình (0 = chưa có). */
    @Volatile
    var myAvatarVersion: Long = 0L
        private set

    private var socket: Socket? = null
    private var username: String = ""
    private var token: String = ""
    private var dbHelper: ChatDBHelper? = null
    private var prefs: SharedPreferences? = null
    private var appContext: Context? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    // null = có nhiều tin mới cùng lúc (gửi bù), màn hình nên tải lại từ SQLite
    private var messageListener: ((IncomingMessage?) -> Unit)? = null
    private var usersListener: (() -> Unit)? = null
    private var authErrorListener: ((String) -> Unit)? = null
    // Đang soạn tin: (roomKey, người đang gõ, đang gõ hay đã dừng)
    private var typingListener: ((String, String, Boolean) -> Unit)? = null
    // Đã xem: (roomKey, người xem, id tin cuối đã xem)
    private var readListener: ((String, String, Long) -> Unit)? = null

    /** Cuộc trò chuyện đang mở trên màn hình (không hiện thông báo cho tin của nó). */
    @Volatile
    var activeRoomKey: String? = null
    // ================= PHIÊN ĐĂNG NHẬP =================

    fun saveSession(context: Context, username: String, token: String) {
        prefs(context).edit().putString("username", username).putString("token", token).apply()
    }

    fun hasSession(context: Context): Boolean =
        prefs(context).getString("token", null) != null && prefs(context).getString("username", null) != null

    fun savedUsername(context: Context): String? = prefs(context).getString("username", null)

    fun savedToken(context: Context): String? = prefs(context).getString("token", null)

    fun setMyAvatarVersion(version: Long) {
        myAvatarVersion = version
        prefs?.edit()?.putLong("avatar_$username", version)?.apply()
    }

    fun logout(context: Context) {
        ChatService.stop(context)
        disconnect()
        prefs(context).edit().remove("username").remove("token").apply()
        users = emptyList()
        groups = emptyList()
        invites = emptyList()
        myAvatarVersion = 0L
    }

    private fun prefs(context: Context): SharedPreferences =
        prefs ?: context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also { prefs = it }

    private fun lastId(): Long = prefs?.getLong("lastId_${SERVER_URL}_$username", 0L) ?: 0L

    private fun saveLastId(id: Long) {
        if (id > lastId()) prefs?.edit()?.putLong("lastId_${SERVER_URL}_$username", id)?.apply()
    }

    // Mốc sửa / thu hồi mới nhất đã nhận, để lần kết nối sau chỉ tải các tin bị sửa sau mốc này
    private fun lastUpdate(): Long = prefs?.getLong("lastUpdate_${SERVER_URL}_$username", 0L) ?: 0L

    private fun saveLastUpdate(time: Long) {
        if (time > lastUpdate()) prefs?.edit()?.putLong("lastUpdate_${SERVER_URL}_$username", time)?.apply()
    }

    // ================= KẾT NỐI =================

    /** Kết nối bằng phiên đã lưu lúc đăng nhập. Gọi nhiều lần cũng không sao. */
    fun connect(context: Context) {
        val p = prefs(context)
        val oldUrl = SERVER_URL
        loadServerUrl(context)
        if (oldUrl != SERVER_URL) disconnect()
        val savedUser = p.getString("username", null) ?: return
        val savedToken = p.getString("token", null) ?: return
        if (socket != null && savedUser == username && savedToken == token) return
        disconnect()

        username = savedUser
        token = savedToken
        dbHelper = ChatDBHelper(context.applicationContext)
        appContext = context.applicationContext
        CallManager.init(context)

        // Dùng dữ liệu lần trước để màn hình có nội dung ngay, kể cả khi chưa có mạng
        myAvatarVersion = p.getLong("avatar_$username", 0L)
        p.getString("users_${SERVER_URL}_$username", null)?.let { cached ->
            try {
                users = parseUsers(JSONArray(cached))
            } catch (e: Exception) {
                Log.e(TAG, "Không đọc được danh sách người dùng đã lưu: ${e.message}")
            }
        }

        p.getString("groups_${SERVER_URL}_$username", null)?.let {
            try { groups = parseGroups(JSONArray(it)) } catch (e: Exception) {}
        }
        p.getString("invites_${SERVER_URL}_$username", null)?.let {
            try { invites = parseInvites(JSONArray(it)) } catch (e: Exception) {}
        }

        try {
            val opts = IO.Options().apply {
                forceNew = true
                reconnection = true
            }
            val s = IO.socket(SERVER_URL, opts)
            socket = s

            // Gửi "hello" mỗi lần kết nối (kể cả tự kết nối lại) để nhận tin bị lỡ
            s.on(Socket.EVENT_CONNECT) {
                Log.d(TAG, "Socket connected: ${s.id()}")
                s.emit("hello", JSONObject().put("token", token).put("lastId", lastId()).put("lastUpdate", lastUpdate()))
                flushOutbox()
            }
            s.on(Socket.EVENT_DISCONNECT) { Log.d(TAG, "Socket disconnected") }
            s.on(Socket.EVENT_CONNECT_ERROR) { args ->
                Log.e(TAG, "Không kết nối được $SERVER_URL: ${args.getOrNull(0)}")
            }
            s.on("receive_message") { args ->
                val msg = (args.getOrNull(0) as? JSONObject)?.let { saveMessage(it) }
                if (msg != null) mainHandler.post {
                    messageListener?.invoke(msg)
                    maybeNotify(msg)
                }
            }
            // Tin bị sửa / thu hồi
            s.on("message_updated") { args ->
                val msg = (args.getOrNull(0) as? JSONObject)?.let { saveMessage(it) }
                if (msg != null) mainHandler.post { messageListener?.invoke(msg.copy(isUpdate = true)) }
            }
            s.on("typing") { args ->
                val o = args.getOrNull(0) as? JSONObject ?: return@on
                mainHandler.post {
                    typingListener?.invoke(o.optString("roomKey"), o.optString("from"), o.optBoolean("typing"))
                }
            }
            s.on("read_update") { args ->
                val o = args.getOrNull(0) as? JSONObject ?: return@on
                mainHandler.post {
                    readListener?.invoke(o.optString("roomKey"), o.optString("username"), o.optLong("lastId"))
                }
            }
            s.on("sync_messages") { args ->
                val list = args.getOrNull(0) as? JSONArray ?: return@on
                for (i in 0 until list.length()) list.optJSONObject(i)?.let { saveMessage(it) }
                if (list.length() > 0) mainHandler.post { messageListener?.invoke(null) }
            }
            s.on("users") { args -> handleUsers(args.getOrNull(0)) }
            s.on("groups") { args -> handleGroups(args.getOrNull(0)) }
            s.on("invites") { args ->
                val list = args.getOrNull(0) as? JSONArray ?: return@on
                invites = parseInvites(list)
                prefs?.edit()?.putString("invites_${SERVER_URL}_$username", list.toString())?.apply()
                mainHandler.post { usersListener?.invoke() }
            }
            s.on("me") { args ->
                val version = (args.getOrNull(0) as? JSONObject)?.optLong("avatarVersion", 0L) ?: 0L
                setMyAvatarVersion(version)
                mainHandler.post { usersListener?.invoke() }
            }
            // Cuộc gọi: chuyển hết cho CallManager
            for (event in CallManager.SERVER_EVENTS) {
                s.on(event) { args ->
                    val data = args.getOrNull(0) as? JSONObject ?: return@on
                    mainHandler.post { CallManager.onServerEvent(event, data) }
                }
            }
            s.on(Socket.EVENT_DISCONNECT) { mainHandler.post { CallManager.onDisconnected() } }
            s.on("auth_error") { args ->
                val error = (args.getOrNull(0) as? JSONObject)?.optString("error")
                    ?: "Vui lòng đăng nhập lại"
                mainHandler.post { authErrorListener?.invoke(error) }
            }

            s.connect()
        } catch (e: URISyntaxException) {
            Log.e(TAG, "Socket URL syntax error: ${e.message}")
        }
    }

    fun disconnect() {
        socket?.off()
        socket?.disconnect()
        socket = null
    }

    fun isConnected(): Boolean = socket?.connected() == true

    /** Gửi một sự kiện lên server; false nếu đang mất kết nối. */
    fun emit(event: String, data: JSONObject): Boolean {
        val s = socket ?: return false
        if (!s.connected()) return false
        s.emit(event, data)
        return true
    }

    // ================= GỬI =================

    /**
     * Gửi tin vào phòng chung (target = null) hoặc nhắn riêng cho target.
     * Tin được lưu vào hàng chờ trong SQLite rồi mới gửi, nên mất mạng cũng không mất tin:
     * khi kết nối lại, các tin trong hàng chờ tự được gửi.
     * Trả về true nếu đang có kết nối (tin được gửi ngay), false nếu tin phải chờ.
     */
    fun sendMessage(target: String?, message: String): Boolean {
        val db = dbHelper ?: return false
        synchronized(this) {
            val myId = db.getOrCreateUserId(username)
            db.insertPendingMessage(myId, roomIdFor(db, myId, target), message, UUID.randomUUID().toString(), target ?: "")
        }
        return flushOutbox()
    }

    /** Phòng SQLite trên máy ứng với đích gửi (xem GROUP_PREFIX). */
    private fun roomIdFor(db: ChatDBHelper, myId: Long, target: String?): Long = when {
        target.isNullOrEmpty() -> PUBLIC_ROOM_ID
        target.startsWith(GROUP_PREFIX) -> db.getOrCreateGroupRoomId(target.removePrefix(GROUP_PREFIX).toLong())
        else -> db.getOrCreatePrivateRoomId(myId, db.getOrCreateUserId(target))
    }

    /** Phòng SQLite của một nhóm (tạo nếu chưa có). */
    fun groupRoomId(groupId: Long): Long = dbHelper?.getOrCreateGroupRoomId(groupId) ?: -1L

    /** Gửi tất cả tin trong hàng chờ. Server bỏ qua tin trùng nhờ clientId. */
    @Synchronized
    private fun flushOutbox(): Boolean {
        val s = socket ?: return false
        val db = dbHelper ?: return false
        if (!s.connected()) return false
        for (row in db.getPendingMessages(db.getOrCreateUserId(username))) {
            val clientId = row[0]
            val target = row[1].orEmpty()
            val payload = roomPayload(target)
                .put("message", row[2])
                .put("clientId", clientId)
            val type = row[3] ?: "text"
            if (type !in MEDIA_TYPES) {
                s.emit("send_message", payload)
                continue
            }
            // Tin ảnh / video / tệp: tải file lên server trước (chạy nền), xong mới gửi tin kèm tên file
            val localPath = row[4] ?: continue
            if (!uploading.add(clientId)) continue
            val uploadToken = token
            // Tên file gốc: với tệp là nội dung tin, với ảnh / video lấy theo file trên máy
            val originalName = if (type == "file") row[2] else File(localPath).name
            thread {
                try {
                    val result = ApiClient.uploadFileBlocking(uploadToken, File(localPath), originalName)
                    val current = socket
                    if (result.fileName != null && current != null && current.connected()) {
                        payload.put("messageType", type)
                        payload.put("fileName", result.fileName)
                        current.emit("send_message", payload)
                    } else if (result.rejected) {
                        // Server từ chối file (quá lớn, sai loại): đánh dấu lỗi, không tự gửi lại nữa
                        dbHelper?.setSendFailed(clientId, true)
                        mainHandler.post {
                            appContext?.let { android.widget.Toast.makeText(it, result.error ?: "Không gửi được file", android.widget.Toast.LENGTH_LONG).show() }
                            messageListener?.invoke(null)
                        }
                    }
                } finally {
                    uploading.remove(clientId)
                }
            }
        }
        return true
    }

    private val uploading = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** Các loại tin có kèm file. */
    val MEDIA_TYPES = setOf("image", "video", "file")

    /** Phần chung của mọi yêu cầu về một cuộc trò chuyện: { roomType, target, groupId }. */
    private fun roomPayload(target: String?): JSONObject = JSONObject().apply {
        val t = target.orEmpty()
        when {
            t.isEmpty() -> put("roomType", "public")
            t.startsWith(GROUP_PREFIX) -> {
                put("roomType", "group")
                put("groupId", t.removePrefix(GROUP_PREFIX).toLong())
            }
            else -> put("roomType", "dm")
        }
        put("target", t)
    }

    /** Gửi lại một tin bị lỗi. */
    fun retryMessage(clientId: String) {
        dbHelper?.setSendFailed(clientId, false)
        flushOutbox()
    }

    /** Xoá một tin chưa gửi được. */
    fun deletePending(clientId: String) {
        dbHelper?.deletePendingMessage(clientId)
    }

    /**
     * Gửi video hoặc tệp tài liệu: chép file vào bộ nhớ của app, cho vào hàng chờ, gửi khi có mạng.
     * kind = "video" hoặc "file". done() chạy trên main thread.
     */
    fun sendFile(context: Context, target: String?, uri: Uri, kind: String, done: (sentNow: Boolean, error: String?) -> Unit) {
        val appContext = context.applicationContext
        val db = dbHelper ?: return done(false, "Chưa đăng nhập")
        thread {
            val result = try {
                val clientId = UUID.randomUUID().toString()
                val (displayName, size) = queryNameAndSize(appContext, uri)
                if (size > MAX_FILE_BYTES) throw IllegalStateException("File quá lớn (tối đa 50 MB)")
                var ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext.isEmpty()) {
                    val mime = appContext.contentResolver.getType(uri).orEmpty()
                    ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime).orEmpty()
                }
                if (ext == "jpeg") ext = "jpg"
                val allowed = if (kind == "video") VIDEO_EXT else FILE_EXT
                if (ext !in allowed) {
                    throw IllegalStateException(
                        if (kind == "video") "Chỉ gửi được video ${VIDEO_EXT.joinToString(", ")}"
                        else "Loại tệp này chưa hỗ trợ. Gửi được: ${FILE_EXT.joinToString(", ")}"
                    )
                }
                val dir = File(appContext.filesDir, "outbox").apply { mkdirs() }
                val file = File(dir, "$clientId.$ext")
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { input.copyTo(it) }
                } ?: throw IllegalStateException("Không đọc được file")
                if (file.length() > MAX_FILE_BYTES) {
                    file.delete()
                    throw IllegalStateException("File quá lớn (tối đa 50 MB)")
                }
                val name = displayName.ifEmpty { "tep.$ext" }
                synchronized(this) {
                    val myId = db.getOrCreateUserId(username)
                    val roomId = roomIdFor(db, myId, target)
                    val content = if (kind == "video") "[Video]" else name
                    db.insertPendingMessage(myId, roomId, content, clientId, target ?: "", kind, file.path, file.length())
                }
                Pair(flushOutbox(), null)
            } catch (e: Exception) {
                Pair(false, e.message ?: "Không gửi được file")
            }
            mainHandler.post { done(result.first, result.second) }
        }
    }

    const val MAX_FILE_BYTES = 50L * 1024 * 1024
    val VIDEO_EXT = listOf("mp4", "3gp", "webm", "mkv", "mov")
    val FILE_EXT = listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "zip", "rar", "7z", "mp3", "m4a", "wav")

    private fun queryNameAndSize(context: Context, uri: Uri): Pair<String, Long> {
        var name = ""
        var size = -1L
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (ni >= 0) name = c.getString(ni).orEmpty()
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (e: Exception) {
        }
        if (name.isEmpty()) name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        return name to size
    }

    // ================= SỬA / THU HỒI / ĐANG GÕ / ĐÃ XEM / PHÂN TRANG / TÌM KIẾM =================

    /** Sửa tin chữ của mình. cb(null) nếu thành công, ngược lại là lỗi. */
    fun editMessage(serverId: Long, text: String, cb: (String?) -> Unit) =
        request("message_edit", JSONObject().put("id", serverId).put("message", text)) { res ->
            cb(if (res == null) "Chưa kết nối được server" else if (res.optBoolean("ok")) null else res.optString("error"))
        }

    /** Thu hồi tin của mình với mọi người. */
    fun recallMessage(serverId: Long, cb: (String?) -> Unit) =
        request("message_recall", JSONObject().put("id", serverId)) { res ->
            cb(if (res == null) "Chưa kết nối được server" else if (res.optBoolean("ok")) null else res.optString("error"))
        }

    /** Báo cho người kia mình đang soạn tin (typing = true) hoặc đã dừng. */
    fun sendTyping(target: String?, typing: Boolean) {
        emit("typing", roomPayload(target).put("typing", typing))
    }

    /** Báo đã xem tới tin lastId. */
    fun markRead(target: String?, lastId: Long) {
        if (lastId > 0) emit("mark_read", roomPayload(target).put("lastId", lastId))
    }

    /** Ai đã xem tới tin nào: cb(map tên -> id tin), null nếu mất kết nối. */
    fun getReads(target: String?, cb: (Map<String, Long>?) -> Unit) =
        request("get_reads", roomPayload(target)) { res ->
            val reads = res?.optJSONObject("reads")
            if (reads == null) cb(null)
            else cb(reads.keys().asSequence().associateWith { reads.optLong(it) })
        }

    /**
     * Tải tin cũ hơn beforeId từ server và lưu vào SQLite.
     * sinceId > 0: tải hết các tin từ sinceId tới beforeId. cb(số tin tải được, còn tin cũ hơn không),
     * cb(-1, true) nếu mất kết nối.
     */
    fun loadHistory(target: String?, beforeId: Long, sinceId: Long = 0L, cb: (Int, Boolean) -> Unit) =
        request("load_history", roomPayload(target).put("beforeId", beforeId).put("sinceId", sinceId)) { res ->
            if (res == null) return@request cb(-1, true)
            val list = res.optJSONArray("messages") ?: JSONArray()
            thread {
                for (i in 0 until list.length()) list.optJSONObject(i)?.let { saveMessage(it, isHistory = true) }
                mainHandler.post { cb(list.length(), res.optBoolean("hasMore")) }
            }
        }

    /** Một ảnh / video / tệp đã gửi trong cuộc trò chuyện. fileName: tên file trên server; name: tên gốc (với tệp). */
    data class MediaItem(
        val serverId: Long, val sender: String, val name: String, val fileName: String,
        val fileSize: Long, val timestamp: Long, val messageType: String
    )

    /**
     * Ảnh / video / tệp của cuộc trò chuyện trên server, mới nhất trước, từng trang (id < beforeId).
     * kind: "media", "image", "video" hoặc "file". cb(null, _) nếu mất kết nối.
     */
    fun listMedia(target: String?, kind: String, beforeId: Long, limit: Int, cb: (List<MediaItem>?, Boolean) -> Unit) =
        request("list_media", roomPayload(target).put("kind", kind).put("beforeId", beforeId).put("limit", limit)) { res ->
            val list = res?.optJSONArray("items")
            if (res == null || list == null || !res.optBoolean("ok")) return@request cb(null, true)
            cb((0 until list.length()).mapNotNull { i ->
                val o = list.optJSONObject(i) ?: return@mapNotNull null
                MediaItem(o.optLong("id"), o.optString("senderName"), o.optString("message"), o.optString("fileName"),
                    o.optLong("fileSize"), o.optLong("timestamp"), o.optString("messageType"))
            }, res.optBoolean("hasMore"))
        }

    data class SearchResult(val serverId: Long, val sender: String, val message: String, val timestamp: Long, val messageType: String)

    /** Tìm tin trong cuộc trò chuyện trên server. cb(null) nếu mất kết nối. */
    fun searchMessages(target: String?, query: String, cb: (List<SearchResult>?) -> Unit) =
        request("search_messages", roomPayload(target).put("query", query)) { res ->
            val list = res?.optJSONArray("messages") ?: return@request cb(null)
            cb((0 until list.length()).mapNotNull { i ->
                val o = list.optJSONObject(i) ?: return@mapNotNull null
                SearchResult(o.optLong("id"), o.optString("senderName"), o.optString("message"),
                    o.optLong("timestamp"), o.optString("messageType", "text"))
            })
        }

    fun setTypingListener(listener: ((String, String, Boolean) -> Unit)?) {
        typingListener = listener
    }

    fun setReadListener(listener: ((String, String, Long) -> Unit)?) {
        readListener = listener
    }

    /** Hiện thông báo khi có tin mới của người khác mà mình không đang mở cuộc trò chuyện đó. */
    private fun maybeNotify(msg: IncomingMessage) {
        val context = appContext ?: return
        if (msg.senderName == username || msg.messageType == "system") return
        if (msg.roomKey(username) == activeRoomKey) return
        ChatNotifier.showMessage(context, username, msg)
    }

    /** Một người có đang online không, và lần cuối online. */
    fun userByName(name: String): RemoteUser? = users.firstOrNull { it.username == name }

    /**
     * Gửi ảnh/GIF: chép ảnh vào bộ nhớ của app (GIF giữ nguyên để còn chuyển động, ảnh thường
     * được thu nhỏ), cho vào hàng chờ, rồi gửi khi có mạng. done() chạy trên main thread.
     */
    fun sendImage(context: Context, target: String?, uri: Uri, done: (sentNow: Boolean, error: String?) -> Unit) {
        val appContext = context.applicationContext
        val db = dbHelper ?: return done(false, "Chưa đăng nhập")
        thread {
            val result = try {
                val clientId = UUID.randomUUID().toString()
                val mime = appContext.contentResolver.getType(uri).orEmpty()
                val raw = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Không đọc được ảnh")
                val keepOriginal = mime == "image/gif" || mime == "image/webp"
                val (bytes, ext) = if (keepOriginal) {
                    raw to (if (mime == "image/gif") "gif" else "webp")
                } else {
                    shrinkToJpeg(raw) to "jpg"
                }
                if (bytes.size > 10 * 1024 * 1024) throw IllegalStateException("Ảnh quá lớn (tối đa 10 MB)")

                val dir = File(appContext.filesDir, "outbox").apply { mkdirs() }
                val file = File(dir, "$clientId.$ext").apply { writeBytes(bytes) }
                synchronized(this) {
                    val myId = db.getOrCreateUserId(username)
                    val roomId = roomIdFor(db, myId, target)
                    val label = if (ext == "gif") "[GIF]" else "[Ảnh]"
                    db.insertPendingMessage(myId, roomId, label, clientId, target ?: "", "image", file.path, file.length())
                }
                Pair(flushOutbox(), null)
            } catch (e: Exception) {
                Pair(false, e.message ?: "Không gửi được ảnh")
            }
            mainHandler.post { done(result.first, result.second) }
        }
    }

    // Thu nhỏ ảnh chụp (thường rất lớn) về cạnh dài tối đa 1600px, nén JPEG
    private fun shrinkToJpeg(raw: ByteArray): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalStateException("File không phải ảnh")
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray()
        }
    }

    /** action: "request" (kết bạn), "accept" (chấp nhận), "cancel" (huỷ lời mời / huỷ kết bạn). */
    fun friendAction(target: String, action: String): Boolean {
        val s = socket ?: return false
        if (!s.connected()) return false
        s.emit("friend_action", JSONObject().put("target", target).put("action", action))
        return true
    }

    // ================= LẮNG NGHE (gọi trên main thread) =================

    fun setMessageListener(listener: ((IncomingMessage?) -> Unit)?) {
        messageListener = listener
    }

    fun setUsersListener(listener: (() -> Unit)?) {
        usersListener = listener
    }

    fun setAuthErrorListener(listener: ((String) -> Unit)?) {
        authErrorListener = listener
    }

    // ================= XỬ LÝ DỮ LIỆU TỪ SERVER =================

    /** Lưu 1 tin từ server vào SQLite (bỏ qua nếu đã có). */
    @Synchronized
    private fun saveMessage(data: JSONObject, isHistory: Boolean = false): IncomingMessage? {
        val db = dbHelper ?: return null
        val serverId = data.optLong("id", -1L)
        val roomType = data.optString("roomType", "public")
        val sender = data.optString("senderName", "")
        val target = data.optString("target", "")
        val text = data.optString("message", "")
        val recalled = data.optBoolean("recalled", false)
        // Tin đã thu hồi có nội dung rỗng
        if (serverId < 0 || sender.isEmpty() || (text.isEmpty() && !recalled)) return null

        // Với tin nhắn riêng: người còn lại là người gửi, trừ khi chính mình gửi
        val partner = if (sender == username) target else sender

        try {
            val myId = db.getOrCreateUserId(username)
            val senderId = db.getOrCreateUserId(sender)
            val roomId = when (roomType) {
                "dm" -> db.getOrCreatePrivateRoomId(myId, db.getOrCreateUserId(partner))
                "group" -> db.getOrCreateGroupRoomId(data.optLong("groupId"))
                else -> PUBLIC_ROOM_ID
            }
            val createdAt = utcFormat().format(Date(data.optLong("timestamp", System.currentTimeMillis())))
            // clientId chỉ có ý nghĩa với tin của chính mình (để xoá khỏi hàng chờ)
            val clientId = if (sender == username) data.optString("clientId", "") else ""
            val messageType = data.optString("messageType", "text")
            val fileName = data.optString("fileName", "")
            // Ảnh mình vừa gửi: chuyển file trên máy sang bộ đệm theo tên file của server,
            // để khỏi phải tải lại ảnh của chính mình
            if (clientId.isNotEmpty() && fileName.isNotEmpty() && appContext != null) {
                db.getPendingFile(clientId)?.let { local ->
                    val src = File(local)
                    if (src.exists()) src.renameTo(MediaLoader.cacheFile(appContext!!, fileName))
                }
            }
            db.insertServerMessage(
                senderId, roomId, text, serverId, createdAt, clientId, messageType, fileName,
                data.optLong("fileSize", 0L), data.optBoolean("edited", false), recalled
            )
            // Tin cũ tải khi cuộn lên không làm thay đổi mốc đồng bộ
            if (!isHistory) {
                saveLastId(serverId)
                saveLastUpdate(data.optLong("updatedAt", 0L))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Không lưu được tin nhắn: ${e.message}")
            return null
        }
        return IncomingMessage(
            roomType, partner, sender, if (recalled) "Tin nhắn đã được thu hồi" else text,
            data.optLong("groupId"), serverId, data.optString("messageType", "text")
        )
    }

    private fun handleUsers(raw: Any?) {
        val list = raw as? JSONArray ?: return
        val result = parseUsers(list)
        dbHelper?.let { db -> result.forEach { db.getOrCreateUserId(it.username) } }
        users = result
        // Lưu lại để lần sau mở app khi mất mạng vẫn có danh sách
        prefs?.edit()?.putString("users_${SERVER_URL}_$username", list.toString())?.apply()
        mainHandler.post { usersListener?.invoke() }
    }

    private fun parseUsers(list: JSONArray): List<RemoteUser> {
        val result = mutableListOf<RemoteUser>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val name = o.optString("username")
            if (name.isEmpty()) continue
            result += RemoteUser(
                username = name,
                online = o.optBoolean("online"),
                friendship = o.optString("friendship", "none"),
                avatarVersion = o.optLong("avatarVersion", 0L),
                lastSeen = o.optLong("lastSeen", 0L)
            )
        }
        return result
    }

    private fun handleGroups(raw: Any?) {
        val list = raw as? JSONArray ?: return
        val result = parseGroups(list)
        groups = result
        prefs?.edit()?.putString("groups_${SERVER_URL}_$username", list.toString())?.apply()
        // Nhóm đã rời hoặc đã bị xoá: xoá tin nhắn của nhóm đó trên máy
        dbHelper?.deleteGroupRoomsExcept(result.map { it.id }.toSet())
        mainHandler.post { usersListener?.invoke() }
    }

    private fun parseGroups(list: JSONArray): List<RemoteGroup> {
        val result = mutableListOf<RemoteGroup>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val members = o.optJSONArray("members") ?: JSONArray()
            result += RemoteGroup(
                id = o.optLong("id"),
                name = o.optString("name"),
                owner = o.optString("owner"),
                members = (0 until members.length()).map { members.optString(it) }
            )
        }
        return result
    }

    private fun parseInvites(list: JSONArray): List<GroupInvite> {
        val result = mutableListOf<GroupInvite>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            result += GroupInvite(
                id = o.optLong("id"),
                groupId = o.optLong("groupId"),
                groupName = o.optString("groupName"),
                from = o.optString("from"),
                createdAt = o.optLong("createdAt"),
                expiresAt = o.optLong("expiresAt")
            )
        }
        return result
    }

    /** Gửi yêu cầu có phản hồi; cb chạy trên main thread với kết quả của server (null nếu mất kết nối). */
    private fun request(event: String, data: JSONObject, cb: (JSONObject?) -> Unit) {
        val s = socket
        if (s == null || !s.connected()) {
            cb(null)
            return
        }
        var done = false
        val timeout = Runnable { if (!done) { done = true; cb(null) } }
        mainHandler.postDelayed(timeout, 8000)
        s.emit(event, arrayOf<Any>(data)) { args ->
            mainHandler.post {
                if (done) return@post
                done = true
                mainHandler.removeCallbacks(timeout)
                cb(args.getOrNull(0) as? JSONObject)
            }
        }
    }

    fun createGroup(name: String, members: List<String>, cb: (JSONObject?) -> Unit) =
        request("group_create", JSONObject().put("name", name).put("members", JSONArray(members)), cb)

    fun inviteToGroup(groupId: Long, members: List<String>, cb: (JSONObject?) -> Unit) =
        request("group_invite", JSONObject().put("groupId", groupId).put("members", JSONArray(members)), cb)

    fun respondInvite(inviteId: Long, accept: Boolean, cb: (JSONObject?) -> Unit) =
        request("group_invite_respond", JSONObject().put("inviteId", inviteId).put("accept", accept), cb)

    fun leaveGroup(groupId: Long, cb: (JSONObject?) -> Unit) =
        request("group_leave", JSONObject().put("groupId", groupId), cb)

    fun groupById(id: Long): RemoteGroup? = groups.firstOrNull { it.id == id }

    fun avatarVersionOf(name: String): Long =
        if (name == username) myAvatarVersion else users.firstOrNull { it.username == name }?.avatarVersion ?: 0L

    // Giống định dạng CURRENT_TIMESTAMP của SQLite (giờ UTC)
    private fun utcFormat() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
}
