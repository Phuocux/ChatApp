package vn.edu.hau.hellohau

import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import android.widget.ImageButton
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.DataBase.ChatDBHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var dbHelper: ChatDBHelper
    private lateinit var adapter: MessageAdapter
    private val messageList = mutableListOf<ChatMessage>()

    private var currentUserId: Long = -1L
    private val currentRoomId: Long = 1L // "Phòng chung"
    private var currentUsername: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        currentUserId = intent.getLongExtra("USER_ID", -1L)
        currentUsername = intent.getStringExtra("USERNAME") ?: ""

        if (currentUserId == -1L || currentUsername.isEmpty()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        dbHelper = ChatDBHelper(this)

        initDefaultData()

        val rvMessages: RecyclerView = findViewById(R.id.rvMessages)
        val etMessage: EditText = findViewById(R.id.etMessage)
        val btnSend: ImageButton = findViewById(R.id.btnSend)
        val btnEmoji: ImageButton = findViewById(R.id.btnEmoji)
        val btnVideoCall: ImageButton = findViewById(R.id.btnVideoCall)

        adapter = MessageAdapter(messageList)
        val layoutManager = LinearLayoutManager(this)
        layoutManager.stackFromEnd = true
        rvMessages.layoutManager = layoutManager
        rvMessages.adapter = adapter

        // Tải danh sách tin nhắn từ SQLite DB
        loadMessages()

        btnEmoji.setOnClickListener {
            etMessage.append("😊 ")
            etMessage.requestFocus()
        }

        // Bấm nút Gọi Video WebRTC
        btnVideoCall.setOnClickListener {
            val intent = Intent(this, CallActivity::class.java).apply {
                putExtra("ROOM_ID", currentRoomId.toString())
                putExtra("IS_CALLER", true)
            }
            startActivity(intent)
        }

        btnSend.setOnClickListener {
            val text = etMessage.text.toString().trim()
            if (text.isNotEmpty()) {
                val timestamp = getCurrentTime()

                // Lưu tin nhắn vào SQLite database
                dbHelper.insertMessage(currentUserId, currentRoomId, text, "text", null)

                // Cập nhật giao diện
                val chatMessage = ChatMessage(
                    senderName = currentUsername,
                    content = text,
                    timestamp = timestamp,
                    isSentByMe = true
                )
                adapter.addMessage(chatMessage)
                rvMessages.smoothScrollToPosition(adapter.itemCount - 1)
                etMessage.text.clear()
            }
        }
    }

    private fun initDefaultData() {
        val existingMessages = dbHelper.getMessages(currentRoomId)
        if (existingMessages.isEmpty()) {
            dbHelper.insertMessage(2, currentRoomId, "Xin chào mọi người!", "text", null)
        }
    }

    private fun loadMessages() {
        messageList.clear()
        val rawMessages = dbHelper.getMessages(currentRoomId)
        for (item in rawMessages) {
            val sender = item[0]
            val content = item[1]
            val createdAt = item[4] ?: ""

            val timeFormatted = formatTime(createdAt)
            val isMe = (sender == currentUsername)
            messageList.add(
                ChatMessage(
                    senderName = sender,
                    content = content,
                    timestamp = timeFormatted,
                    isSentByMe = isMe
                )
            )
        }
        adapter.notifyDataSetChanged()
    }

    private fun getCurrentTime(): String {
        val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
        return sdf.format(Date())
    }

    private fun formatTime(rawTimestamp: String): String {
        return if (rawTimestamp.length >= 16) {
            rawTimestamp.substring(11, 16)
        } else if (rawTimestamp.isNotEmpty()) {
            rawTimestamp
        } else {
            getCurrentTime()
        }
    }
}
