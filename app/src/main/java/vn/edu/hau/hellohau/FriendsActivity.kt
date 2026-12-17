package vn.edu.hau.hellohau

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.DataBase.ChatDBHelper
import vn.edu.hau.hellohau.socket.SocketManager

/**
 * Bạn bè:
 * - list trên: mọi người trên server mà mình chưa kết bạn (lọc theo ô tìm kiếm);
 * - list dưới: bạn bè đã kết bạn (bấm vào để nhắn tin).
 */
class FriendsActivity : AppCompatActivity() {

    private lateinit var dbHelper: ChatDBHelper
    private var currentUserId: Long = -1L
    private var currentUsername: String = ""
    private val strangers = mutableListOf<FriendItem>()
    private val friends = mutableListOf<FriendItem>()
    private lateinit var etSearch: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.friends)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.mainFriends)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        dbHelper = ChatDBHelper(this)
        currentUserId = intent.getLongExtra("USER_ID", 1L)
        currentUsername = intent.getStringExtra("USERNAME") ?: "Nguyễn Văn A"

        etSearch = findViewById(R.id.etSearchFriends)
        etSearch.doAfterTextChanged { loadFriends() }

        findViewById<RecyclerView>(R.id.rvStrangers).adapter = FriendsAdapter(strangers) { onAction(it) }
        findViewById<RecyclerView>(R.id.rvFriends).adapter =
            FriendsAdapter(friends, onItemClick = { openChat(it) }) { onAction(it) }

        BottomNav.setup(this, BottomNav.Tab.FRIENDS)
    }

    override fun onResume() {
        super.onResume()
        SocketManager.connect(this)
        loadFriends()
        SocketManager.setUsersListener { loadFriends() }
    }

    override fun onPause() {
        SocketManager.setUsersListener(null)
        super.onPause()
    }

    private fun onAction(friend: FriendItem) {
        when (friend.friendshipStatus) {
            "none" -> send(friend, "request", "Đã gửi lời mời kết bạn đến ${friend.name}")
            "received_pending" -> send(friend, "accept", "Đã chấp nhận lời mời kết bạn!")
            "sent_pending" -> send(friend, "cancel", "Đã hủy yêu cầu kết bạn")
            "accepted" -> com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Hủy kết bạn")
                .setMessage("Hủy kết bạn với ${friend.name}?")
                .setPositiveButton("Hủy kết bạn") { _, _ -> send(friend, "cancel", "Đã hủy kết bạn") }
                .setNegativeButton("Không", null)
                .show()
        }
    }

    private fun send(friend: FriendItem, action: String, message: String) {
        if (!SocketManager.friendAction(friend.name, action)) {
            Toast.makeText(this, "Chưa kết nối được server", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun openChat(friend: FriendItem) {
        startActivity(Intent(this, MainActivity::class.java).apply {
            putExtra("USER_ID", currentUserId)
            putExtra("USERNAME", currentUsername)
            putExtra("ROOM_ID", SocketManager.PUBLIC_ROOM_ID)
            putExtra("TARGET_USER_ID", friend.id)
            putExtra("ROOM_NAME", friend.name)
        })
    }

    /** Danh sách tài khoản và trạng thái kết bạn lấy từ server. */
    private fun loadFriends() {
        val query = etSearch.text.toString().trim()
        strangers.clear()
        friends.clear()
        for (u in SocketManager.users) {
            val item = FriendItem(
                id = dbHelper.getOrCreateUserId(u.username),
                name = u.username,
                status = when (u.friendship) {
                    "sent_pending" -> "Đã gửi lời mời"
                    "received_pending" -> "Muốn kết bạn với bạn"
                    else -> if (u.online) "Đang hoạt động" else "Ngoại tuyến"
                },
                isOnline = u.online,
                friendshipStatus = u.friendship,
                avatarVersion = u.avatarVersion
            )
            if (u.friendship == "accepted") friends += item
            else if (query.isEmpty() || u.username.contains(query, ignoreCase = true)) strangers += item
        }
        // Người đang chờ mình đồng ý lên đầu
        strangers.sortBy { if (it.friendshipStatus == "received_pending") 0 else 1 }

        findViewById<RecyclerView>(R.id.rvStrangers).adapter?.notifyDataSetChanged()
        findViewById<RecyclerView>(R.id.rvFriends).adapter?.notifyDataSetChanged()
        findViewById<TextView>(R.id.tvStrangersEmpty).apply {
            visibility = if (strangers.isEmpty()) View.VISIBLE else View.GONE
            text = if (query.isEmpty()) "Không có ai" else "Không tìm thấy \"$query\""
        }
        findViewById<TextView>(R.id.tvFriendsEmpty).visibility = if (friends.isEmpty()) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvFriendsHeader).text = "Bạn bè (${friends.size})"
        BottomNav.updateBadge(this)
    }
}
