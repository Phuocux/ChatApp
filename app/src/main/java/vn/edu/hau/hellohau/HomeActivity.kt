package vn.edu.hau.hellohau

import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.DataBase.ChatDBHelper
import vn.edu.hau.hellohau.socket.SocketManager

class HomeActivity : AppCompatActivity() {

    private lateinit var dbHelper: ChatDBHelper
    private var currentUserId: Long = -1L
    private var currentUsername: String = ""
    private lateinit var etSearch: EditText
    private lateinit var rvShortcut: RecyclerView
    /** Toàn bộ cuộc trò chuyện (chưa lọc theo ô tìm kiếm), dùng cho Shortcut. */
    private var allConversations: List<ConversationItem> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.home)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.mainHome)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        dbHelper = ChatDBHelper(this)

        currentUserId = intent.getLongExtra("USER_ID", 1L)
        currentUsername = intent.getStringExtra("USERNAME") ?: "Nguyễn Văn A"

        // Shortcut: danh sách ngang các cuộc trò chuyện đã ghim
        rvShortcut = findViewById(R.id.rvShortcut)

        // Kết nối tới server chat trong mạng LAN
        SocketManager.connect(this)

        // Server không nhận phiên đăng nhập (vd. đã xoá dữ liệu server): quay về màn hình đăng nhập
        SocketManager.setAuthErrorListener { error ->
            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            SocketManager.logout(this)
            startActivity(Intent(this, LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            })
            finish()
        }

        // Ô tìm kiếm: lọc danh sách trò chuyện theo tên
        etSearch = findViewById(R.id.etSearch)
        etSearch.doAfterTextChanged { loadConversations() }

        // Nút "+" góc trên bên phải: tạo nhóm chat
        findViewById<ImageButton>(R.id.btnCreateGroup).setOnClickListener {
            startActivity(Intent(this, CreateGroupActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
            })
        }

        BottomNav.setup(this, BottomNav.Tab.CHAT)

        // Chạy nền để vẫn nhận tin khi thoát app; Android 13+ cần xin quyền hiện thông báo
        vn.edu.hau.hellohau.socket.ChatService.start(this)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 10)
        }
    }

    override fun onResume() {
        super.onResume()
        loadConversations()
        BottomNav.updateBadge(this)
        // Có tin nhắn mới, người dùng / nhóm / lời mời thay đổi thì tải lại danh sách
        SocketManager.setMessageListener { loadConversations() }
        SocketManager.setUsersListener {
            loadConversations()
            BottomNav.updateBadge(this)
        }
    }

    override fun onDestroy() {
        SocketManager.setAuthErrorListener(null)
        super.onDestroy()
    }

    override fun onPause() {
        SocketManager.setMessageListener(null)
        SocketManager.setUsersListener(null)
        super.onPause()
    }

    // Giờ nếu là hôm nay, ngày/tháng nếu là ngày khác
    private fun timeOf(lastMsg: Array<String>?): String {
        val raw = lastMsg?.get(2) ?: return ""
        if (raw.length < 16) return ""
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        return if (raw.startsWith(today)) raw.substring(11, 16) else raw.substring(8, 10) + "/" + raw.substring(5, 7)
    }

    /** Nội dung xem trước của tin cuối: ảnh / video / tệp / tin đã thu hồi. */
    private fun previewOf(lastMsg: Array<String>?, fallback: String): String {
        if (lastMsg == null) return fallback
        if (lastMsg.getOrNull(4) == "1") return "Tin nhắn đã được thu hồi"
        return when (lastMsg.getOrNull(3)) {
            "image" -> if (lastMsg[1] == "[GIF]") "🖼 GIF" else "🖼 Ảnh"
            "video" -> "🎬 Video"
            "file" -> "📎 ${lastMsg[1]}"
            else -> lastMsg[1] ?: fallback
        }
    }

    // Tin của mình hiện "Bạn: ..." thay vì tên mình
    private fun displaySender(lastMsg: Array<String>?, fallback: String): String {
        val sender = senderOf(lastMsg, fallback)
        return if (sender == currentUsername) "Bạn" else sender
    }

    // Tin hệ thống (vd. "X đã tham gia nhóm") hiện không kèm tên người gửi
    private fun senderOf(lastMsg: Array<String>?, fallback: String): String =
        if (lastMsg?.getOrNull(3) == "system") "" else lastMsg?.get(0) ?: fallback

    private fun loadConversations() {
        val rvConversations = findViewById<RecyclerView>(R.id.rvConversations)
        val conversationList = mutableListOf<ConversationItem>()

        // 1. Phòng hoạt động chung (Room ID = 1)
        val lastPublic = dbHelper.getLastMessage(1L)
        conversationList.add(
            ConversationItem(
                id = 1L,
                name = "Phòng hoạt động chung",
                senderName = if (lastPublic != null) displaySender(lastPublic, "") else "Hệ thống",
                lastMessage = previewOf(lastPublic, "Chào mừng tất cả thành viên tham gia trao đổi!"),
                time = if (lastPublic != null) timeOf(lastPublic) else "Mới nhất",
                isOnline = true,
                unreadCount = dbHelper.countUnread(1L, currentUserId),
                sortTime = lastPublic?.getOrNull(5) ?: ""
            )
        )

        // 2. Các nhóm mình đang ở
        for (g in SocketManager.groups) {
            val roomId = dbHelper.findGroupRoomId(g.id)
            val lastMsg = if (roomId != -1L) dbHelper.getLastMessage(roomId) else null
            conversationList.add(
                ConversationItem(
                    id = g.id,
                    name = g.name,
                    senderName = displaySender(lastMsg, ""),
                    lastMessage = previewOf(lastMsg, "${g.members.size} thành viên"),
                    time = timeOf(lastMsg),
                    isOnline = false,
                    groupId = g.id,
                    unreadCount = if (roomId != -1L) dbHelper.countUnread(roomId, currentUserId) else 0,
                    sortTime = lastMsg?.getOrNull(5) ?: ""
                )
            )
        }

        // 3. Tài khoản khác lấy từ server, tin nhắn cuối lấy từ SQLite trên máy
        for (u in SocketManager.users) {
            val uName = u.username
            val uId = dbHelper.getOrCreateUserId(uName)
            // Phòng riêng được lưu theo tên "private_<id nhỏ>_<id lớn>", không phải theo id người dùng
            val privateRoomId = dbHelper.findPrivateRoomId(currentUserId, uId)
            val lastMsg = if (privateRoomId != -1L) dbHelper.getLastMessage(privateRoomId) else null
            // Chỉ hiện bạn bè và người đã từng nhắn tin với mình
            if (u.friendship != "accepted" && lastMsg == null) continue

            conversationList.add(
                ConversationItem(
                    id = uId,
                    name = uName,
                    senderName = if (lastMsg == null) "" else displaySender(lastMsg, uName),
                    lastMessage = previewOf(lastMsg, "Bấm để bắt đầu trò chuyện"),
                    time = timeOf(lastMsg),
                    isOnline = u.online,
                    isUnread = false,
                    avatarVersion = u.avatarVersion,
                    unreadCount = if (privateRoomId != -1L) dbHelper.countUnread(privateRoomId, currentUserId) else 0,
                    sortTime = lastMsg?.getOrNull(5) ?: ""
                )
            )
        }

        // Phòng chung luôn ở đầu, còn lại cuộc trò chuyện có tin mới nhất lên trước
        val sorted = listOf(conversationList.first()) +
            conversationList.drop(1).sortedByDescending { it.sortTime }
        conversationList.clear()
        conversationList.addAll(sorted)

        val query = etSearch.text.toString().trim()
        val shown = if (query.isEmpty()) conversationList
        else conversationList.filter { it.name.contains(query, ignoreCase = true) }

        rvConversations.adapter = ConversationAdapter(
            shown,
            onItemClick = { item -> openConversation(item) },
            onItemLongClick = { item -> confirmTogglePin(item) }
        )

        allConversations = conversationList.toList()
        renderShortcuts()
    }

    /** Shortcut: nút "+" ở ô đầu, sau đó là các cuộc đã ghim, cuộc có tin mới nhất đứng trước. */
    private fun renderShortcuts() {
        val keys = ShortcutStore.pinned(this, currentUsername)
        val pinned = allConversations
            .filter { ShortcutStore.keyOf(it) in keys }
            .sortedByDescending { it.sortTime }
        rvShortcut.adapter = ShortcutAdapter(
            pinned,
            onAddClick = { showPinPicker() },
            onItemClick = { openConversation(it) },
            onItemLongClick = { confirmTogglePin(it) }
        )
    }

    /** Bấm "+": mở bảng chọn các cuộc trò chuyện để ghim / bỏ ghim lên Shortcut. */
    private fun showPinPicker() {
        if (allConversations.isEmpty()) {
            Toast.makeText(this, "Chưa có cuộc trò chuyện nào để ghim", Toast.LENGTH_SHORT).show()
            return
        }
        PinPickerSheet(this, currentUsername, allConversations) { renderShortcuts() }.show()
    }

    /** Nhấn giữ một cuộc trò chuyện (ở danh sách hoặc Shortcut) để ghim / bỏ ghim. */
    private fun confirmTogglePin(item: ConversationItem) {
        val pinned = ShortcutStore.isPinned(this, currentUsername, item)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(item.name)
            .setMessage(if (pinned) "Bỏ ghim cuộc trò chuyện này khỏi Shortcut?" else "Ghim cuộc trò chuyện này lên Shortcut?")
            .setPositiveButton(if (pinned) "Bỏ ghim" else "Ghim") { _, _ ->
                if (pinned) ShortcutStore.unpin(this, currentUsername, item)
                else ShortcutStore.pin(this, currentUsername, item)
                renderShortcuts()
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    private fun openConversation(item: ConversationItem) {
        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra("USER_ID", currentUserId)
            putExtra("USERNAME", currentUsername)
            putExtra("ROOM_ID", SocketManager.PUBLIC_ROOM_ID)
            putExtra("ROOM_NAME", item.name)
            when {
                item.groupId != 0L -> {
                    putExtra("GROUP_ID", item.groupId)
                    putExtra("TARGET_USER_ID", -1L)
                }
                item.id == SocketManager.PUBLIC_ROOM_ID && item.name == "Phòng hoạt động chung" ->
                    putExtra("TARGET_USER_ID", -1L)
                else -> putExtra("TARGET_USER_ID", item.id)
            }
        }
        startActivity(intent)
    }
}
