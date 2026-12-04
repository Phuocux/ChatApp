package vn.edu.hau.hellohau

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.DataBase.ChatDBHelper

class FriendsActivity : AppCompatActivity() {

    private lateinit var dbHelper: ChatDBHelper
    private var currentUserId: Long = -1L
    private var currentUsername: String = ""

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

        val etAddFriend = findViewById<EditText>(R.id.etAddFriend)
        val btnAddFriend = findViewById<Button>(R.id.btnAddFriend)
        val rvFriends = findViewById<RecyclerView>(R.id.rvFriends)

        // Nạp danh sách tài khoản thực tế từ CSDL SQLite kèm trạng thái kết bạn
        val friendsList = mutableListOf<FriendItem>()
        val dbUsers = dbHelper.getAllUsersExcept(currentUserId)

        for (u in dbUsers) {
            val uId = u[0].toLongOrNull() ?: 2L
            val uName = u[1]
            val status = dbHelper.getFriendshipStatus(currentUserId, uId)
            friendsList.add(
                FriendItem(
                    id = uId,
                    name = uName,
                    status = "Người dùng hệ thống",
                    isOnline = true,
                    friendshipStatus = status
                )
            )
        }

        if (dbUsers.isEmpty()) {
            friendsList.add(FriendItem(2, "Ankara Messi", "Đang hoạt động", isOnline = true, friendshipStatus = "accepted"))
            friendsList.add(FriendItem(3, "Thành viên B", "Hoạt động 5 phút trước", isOnline = false, friendshipStatus = "received_pending"))
        }

        val adapter = FriendsAdapter(friendsList) { friend ->
            when (friend.friendshipStatus) {
                "none" -> {
                    dbHelper.sendFriendRequest(currentUserId, friend.id)
                    friend.friendshipStatus = "sent_pending"
                    Toast.makeText(this, "Đã gửi lời mời kết bạn đến ${friend.name}", Toast.LENGTH_SHORT).show()
                }
                "sent_pending" -> {
                    dbHelper.cancelFriendRequest(currentUserId, friend.id)
                    friend.friendshipStatus = "none"
                    Toast.makeText(this, "Đã hủy yêu cầu kết bạn", Toast.LENGTH_SHORT).show()
                }
                "received_pending" -> {
                    dbHelper.acceptFriend(currentUserId, friend.id)
                    friend.friendshipStatus = "accepted"
                    Toast.makeText(this, "Đã chấp nhận lời mời kết bạn!", Toast.LENGTH_SHORT).show()
                }
                "accepted" -> {
                    dbHelper.cancelFriendRequest(currentUserId, friend.id)
                    friend.friendshipStatus = "none"
                    Toast.makeText(this, "Đã hủy kết bạn", Toast.LENGTH_SHORT).show()
                }
            }
            rvFriends.adapter?.notifyDataSetChanged()
        }

        rvFriends.adapter = adapter

        btnAddFriend.setOnClickListener {
            val username = etAddFriend.text.toString().trim()
            if (username.isNotEmpty()) {
                Toast.makeText(this, "Đã gửi yêu cầu kết bạn đến $username", Toast.LENGTH_SHORT).show()
                etAddFriend.text.clear()
            } else {
                Toast.makeText(this, "Vui lòng nhập username", Toast.LENGTH_SHORT).show()
            }
        }

        // Bottom Nav Listeners
        val btnNavChat = findViewById<ImageButton>(R.id.btnNavChat)
        val btnNavHome = findViewById<ImageButton>(R.id.btnNavHome)
        val btnNavProfile = findViewById<ImageButton>(R.id.btnNavProfile)

        btnNavChat.setOnClickListener {
            val intent = Intent(this, HomeActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
            }
            startActivity(intent)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            finish()
        }

        btnNavHome.setOnClickListener {
            val intent = Intent(this, HomeActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
            }
            startActivity(intent)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            finish()
        }

        btnNavProfile.setOnClickListener {
            val intent = Intent(this, ProfileActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
            }
            startActivity(intent)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            finish()
        }
    }
}
