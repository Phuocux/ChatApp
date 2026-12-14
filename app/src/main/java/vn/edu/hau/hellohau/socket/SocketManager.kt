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
        val groupId: Long = 0L  // với "group": id nhóm trên server
    )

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
        val avatarVersion: Long // 0 = chưa có ảnh đại diện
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
                s.emit("hello", JSONObject().put("token", token).put("lastId", lastId()))
                flushOutbox()
            }
            s.on(Socket.EVENT_DISCONNECT) { Log.d(TAG, "Socket disconnected") }
            s.on(Socket.EVENT_CONNECT_ERROR) { args ->
                Log.e(TAG, "Không kết nối được $SERVER_URL: ${args.getOrNull(0)}")
            }
            s.on("receive_message") { args ->
                val msg = (args.getOrNull(0) as? JSONObject)?.let { saveMessage(it) }
                if (msg != null) mainHandler.post { messageListener?.invoke(msg) }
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
            val payload = JSONObject().apply {
                when {
                    target.isEmpty() -> put("roomType", "public")
                    target.startsWith(GROUP_PREFIX) -> {
                        put("roomType", "group")
                        put("groupId", target.removePrefix(GROUP_PREFIX).toLong())
                    }
                    else -> put("roomType", "dm")
                }
                put("target", target)
                put("message", row[2])
                put("clientId", clientId)
            }
            if (row[3] != "image") {
                s.emit("send_message", payload)
                continue
            }
            // Tin ảnh: tải file lên server trước (chạy nền), xong mới gửi tin kèm tên file
            val localPath = row[4] ?: continue
            if (!uploading.add(clientId)) continue
            val uploadToken = token
            thread {
                try {
                    val fileName = ApiClient.uploadImageBlocking(uploadToken, File(localPath))
                    val current = socket
                    if (fileName != null && current != null && current.connected()) {
                        payload.put("messageType", "image")
                        payload.put("fileName", fileName)
                        current.emit("send_message", payload)
                    }
                } finally {
                    uploading.remove(clientId)
                }
            }
        }
        return true
    }

    private val uploading = java.util.Collections.synchronizedSet(mutableSetOf<String>())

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
                    db.insertPendingMessage(myId, roomId, label, clientId, target ?: "", "image", file.path)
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
    private fun saveMessage(data: JSONObject): IncomingMessage? {
        val db = dbHelper ?: return null
        val serverId = data.optLong("id", -1L)
        val roomType = data.optString("roomType", "public")
        val sender = data.optString("senderName", "")
        val target = data.optString("target", "")
        val text = data.optString("message", "")
        if (serverId < 0 || sender.isEmpty() || text.isEmpty()) return null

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
            db.insertServerMessage(senderId, roomId, text, serverId, createdAt, clientId, messageType, fileName)
            saveLastId(serverId)
        } catch (e: Exception) {
            Log.e(TAG, "Không lưu được tin nhắn: ${e.message}")
            return null
        }
        return IncomingMessage(roomType, partner, sender, text, data.optLong("groupId"))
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
                avatarVersion = o.optLong("avatarVersion", 0L)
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
