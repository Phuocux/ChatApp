package vn.edu.hau.hellohau

import android.content.Intent
import android.os.Bundle
import android.widget.ImageButton
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.DataBase.ChatDBHelper

class HomeActivity : AppCompatActivity() {

    private lateinit var dbHelper: ChatDBHelper
    private var currentUserId: Long = -1L
    private var currentUsername: String = ""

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

        // Middle Conversations Vertical List - Nạp dữ liệu thực từ CSDL SQLite
        val rvConversations = findViewById<RecyclerView>(R.id.rvConversations)
        val conversationList = mutableListOf<ConversationItem>()

        // 1. Lấy tin nhắn mới nhất trong Phòng hoạt động chung (Room ID = 1)
        val lastGroupMsg = dbHelper.getLastMessage(1L)
        val groupSender = lastGroupMsg?.get(0) ?: "Hệ thống"
        val groupContent = lastGroupMsg?.get(1) ?: "Chào mừng tất cả thành viên tham gia trao đổi!"
        val groupTime = if (lastGroupMsg != null && lastGroupMsg[2].length >= 16) lastGroupMsg[2].substring(11, 16) else "Mới nhất"

        conversationList.add(
            ConversationItem(
                id = 1L,
                name = "Phòng hoạt động chung",
                senderName = groupSender,
                lastMessage = groupContent,
                time = groupTime,
                isOnline = true,
                isUnread = true
            )
        )

        // 2. Lấy danh sách các tài khoản người dùng khác từ CSDL và đọc tin nhắn thực tế
        val otherUsers = dbHelper.getAllUsersExcept(currentUserId)
        for (u in otherUsers) {
            val uId = u[0].toLongOrNull() ?: continue
            val uName = u[1]
            val lastMsg = dbHelper.getLastMessage(uId)

            if (lastMsg != null) {
                val timeFormatted = if (lastMsg[2].length >= 16) lastMsg[2].substring(11, 16) else "Mới nhất"
                conversationList.add(
                    ConversationItem(
                        id = uId,
                        name = uName,
                        senderName = lastMsg[0],
                        lastMessage = lastMsg[1],
                        time = timeFormatted,
                        isOnline = true,
                        isUnread = false
                    )
                )
            }
        }

        rvConversations.adapter = ConversationAdapter(conversationList) { item ->
            val intent = Intent(this, MainActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
                putExtra("ROOM_ID", item.id)

                putExtra("TARGET_USER_ID", item.id)
                putExtra("ROOM_NAME", item.name)
            }
            startActivity(intent)
        }

        // Bottom Navigation Listeners
        val btnNavFriends = findViewById<ImageButton>(R.id.btnNavFriends)
        btnNavFriends.setOnClickListener {
            val intent = Intent(this, FriendsActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
            }
            startActivity(intent)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }

        val btnNavProfile = findViewById<ImageButton>(R.id.btnNavProfile)
        btnNavProfile.setOnClickListener {
            val intent = Intent(this, ProfileActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
            }
            startActivity(intent)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
