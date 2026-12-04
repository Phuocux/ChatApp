package vn.edu.hau.hellohau

import android.content.Intent
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView

class HomeActivity : AppCompatActivity() {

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

        currentUserId = intent.getLongExtra("USER_ID", 1L)
        currentUsername = intent.getStringExtra("USERNAME") ?: "Nguyễn Văn A"

        // Top Stories Horizontal List
        val rvStories = findViewById<RecyclerView>(R.id.rvStories)
        val storiesList = listOf(true, true, true, true, true)
        rvStories.adapter = StoryAdapter(storiesList)

        // Middle Conversations Vertical List
        val rvConversations = findViewById<RecyclerView>(R.id.rvConversations)
        val conversationList = listOf(
            ConversationItem(
                id = 1L,
                name = "Phòng hoạt động chung",
                senderName = "Hệ thống",
                lastMessage = "Chào mừng tất cả thành viên tham gia trao đổi!",
                time = "Mới nhất",
                isOnline = true,
                isUnread = true
            ),
            ConversationItem(
                id = 2L,
                name = "Ankara Messi",
                senderName = "Messi",
                lastMessage = "Bạn có tin nhắn mới",
                time = "10:37",
                isOnline = true,
                isUnread = true
            ),
            ConversationItem(
                id = 3L,
                name = "Thành viên B",
                senderName = "Bạn",
                lastMessage = "Alo cậu ơi",
                time = "10:37",
                isOnline = false,
                isUnread = false
            ),
            ConversationItem(
                id = 4L,
                name = "Nhóm Học Tập",
                senderName = "Ankara Messi",
                lastMessage = "Gặp nhau ở đâu?",
                time = "10:37",
                isOnline = true,
                isUnread = true
            )
        )

        rvConversations.adapter = ConversationAdapter(conversationList) { item ->
            val intent = Intent(this, MainActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
                putExtra("ROOM_ID", item.id)
                putExtra("ROOM_NAME", item.name)
            }
            startActivity(intent)
        }
    }
}
