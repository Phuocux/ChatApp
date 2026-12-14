package vn.edu.hau.hellohau

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.DataBase.ChatDBHelper
import vn.edu.hau.hellohau.socket.SocketManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var dbHelper: ChatDBHelper
    private lateinit var adapter: MessageAdapter
    private val messageList = mutableListOf<ChatMessage>()

    private var currentUserId: Long = -1L
    private var currentRoomId: Long = 1L // "Phòng hoạt động chung"
    private var targetUserId: Long = -1L
    private var currentUsername: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        currentUserId = intent.getLongExtra("USER_ID", -1L)
        currentUsername = intent.getStringExtra("USERNAME") ?: ""
        currentRoomId = intent.getLongExtra("ROOM_ID", 1L)
        targetUserId = intent.getLongExtra("TARGET_USER_ID", -1L)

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

        // Phân biệt phòng chat nhóm "Phòng hoạt động chung" (ID=1) và phòng chat riêng 1-1
        if (targetUserId != -1L && targetUserId != currentUserId && targetUserId != 1L) {
            currentRoomId = dbHelper.getOrCreatePrivateRoomId(currentUserId, targetUserId)
        }

        initDefaultData()

        val tvChatTitle: TextView = findViewById(R.id.tvChatTitle)
        val layoutBottomInput: LinearLayout = findViewById(R.id.layoutBottomInput)
        val roomName = intent.getStringExtra("ROOM_NAME")


        if (!roomName.isNullOrEmpty()) {
            tvChatTitle.text = roomName
        } else {
            tvChatTitle.text = "Phòng hoạt động chung"
        }

        // Đảm bảo Khung nhập tin nhắn luôn hiển thị mượt mà
        layoutBottomInput.visibility = View.VISIBLE


        val rvMessages: RecyclerView = findViewById(R.id.rvMessages)
        val etMessage: EditText = findViewById(R.id.etMessage)
        val btnSend: ImageButton = findViewById(R.id.btnSend)
        val btnBack: ImageButton = findViewById(R.id.btnBack)
        val btnAudioCall: ImageButton = findViewById(R.id.btnAudioCall)
        val btnVideoCall: ImageButton = findViewById(R.id.btnVideoCall)

        adapter = MessageAdapter(messageList)
        val layoutManager = LinearLayoutManager(this)
        layoutManager.stackFromEnd = true
        rvMessages.layoutManager = layoutManager
        rvMessages.adapter = adapter

        // Tải danh sách tin nhắn từ SQLite DB của phòng tương ứng
        loadMessages()

        // Kết nối Socket.IO
        initSocket()

        btnBack.setOnClickListener {
            finish()
        }

        btnAudioCall.setOnClickListener {
            Toast.makeText(this, "Đang khởi tạo cuộc gọi thoại...", Toast.LENGTH_SHORT).show()
        }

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

                // Lưu tin nhắn vào SQLite database theo đúng ID phòng riêng/nhóm
                dbHelper.insertMessage(currentUserId, currentRoomId, text, "text", null)

                // Gửi qua Socket.IO tới các thiết bị khác trong cùng phòng
                SocketManager.sendMessage(currentRoomId.toString(), currentUserId, currentUsername, text)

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

    private fun initSocket() {
        SocketManager.connect()
        SocketManager.joinRoom(currentRoomId.toString(), currentUsername)

        // Lắng nghe tin nhắn mới từ Socket.IO server
        SocketManager.onNewMessage { senderId, senderName, messageText ->
            if (senderId != currentUserId) {
                runOnUiThread {
                    val timestamp = getCurrentTime()
                    val chatMessage = ChatMessage(
                        senderName = senderName,
                        content = messageText,
                        timestamp = timestamp,
                        isSentByMe = false
                    )
                    adapter.addMessage(chatMessage)
                    val rvMessages: RecyclerView = findViewById(R.id.rvMessages)
                    rvMessages.smoothScrollToPosition(adapter.itemCount - 1)
                }
            }
        }
    }

    private fun initDefaultData() {
        val existingMessages = dbHelper.getMessages(currentRoomId)
        if (existingMessages.isEmpty() && currentRoomId == 1L) {
            dbHelper.insertMessage(2, 1L, "Chào mừng đến với Phòng hoạt động chung!", "text", null)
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

    override fun onDestroy() {
        SocketManager.removeMessageListener()
        super.onDestroy()
    }
}
