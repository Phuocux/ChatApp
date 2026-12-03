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
            ConversationItem(1, "Ankara Messi", "Bạn có tin nhắn mới", "10:37", true),
            ConversationItem(2, "Ankara Messi", "Bạn có tin nhắn mới", "10:37", false),
            ConversationItem(3, "Ankara Messi", "Bạn có tin nhắn mới", "10:37", true),
            ConversationItem(4, "Ankara Messi", "Bạn có tin nhắn mới", "10:37", true),
            ConversationItem(5, "Ankara Messi", "Bạn có tin nhắn mới", "10:37", true),
            ConversationItem(6, "Ankara Messi", "Bạn có tin nhắn mới", "10:37", true),
            ConversationItem(7, "Ankara Messi", "Bạn có tin nhắn mới", "10:37", true)
        )

        rvConversations.adapter = ConversationAdapter(conversationList) { item ->
            val intent = Intent(this, MainActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
                putExtra("ROOM_NAME", item.name)
            }
            startActivity(intent)
        }
    }
}
