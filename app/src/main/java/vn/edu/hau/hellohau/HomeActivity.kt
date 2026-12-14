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

        // Top Stories Horizontal List
        val rvStories = findViewById<RecyclerView>(R.id.rvStories)
        val storiesList = listOf(true, true, true, true, true)
        rvStories.adapter = StoryAdapter(storiesList)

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

    private fun timeOf(lastMsg: Array<String>?): String =
        if (lastMsg != null && lastMsg[2].length >= 16) lastMsg[2].substring(11, 16) else ""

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
                senderName = lastPublic?.get(0) ?: "Hệ thống",
                lastMessage = lastPublic?.get(1) ?: "Chào mừng tất cả thành viên tham gia trao đổi!",
                time = if (lastPublic != null) timeOf(lastPublic) else "Mới nhất",
                isOnline = true,
                isUnread = true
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
                    senderName = senderOf(lastMsg, ""),
                    lastMessage = lastMsg?.get(1) ?: "${g.members.size} thành viên",
                    time = timeOf(lastMsg),
                    isOnline = false,
                    groupId = g.id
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

            conversationList.add(
                ConversationItem(
                    id = uId,
                    name = uName,
                    senderName = senderOf(lastMsg, uName),
                    lastMessage = lastMsg?.get(1) ?: "Bấm để bắt đầu trò chuyện",
                    time = timeOf(lastMsg),
                    isOnline = u.online,
                    isUnread = false,
                    avatarVersion = u.avatarVersion
                )
            )
        }

        val query = etSearch.text.toString().trim()
        val shown = if (query.isEmpty()) conversationList
        else conversationList.filter { it.name.contains(query, ignoreCase = true) }

        rvConversations.adapter = ConversationAdapter(shown) { item -> openConversation(item) }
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
