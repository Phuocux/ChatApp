package vn.edu.hau.hellohau

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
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
import vn.edu.hau.hellohau.socket.AvatarLoader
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
    private var dmTarget: String? = null // null = phòng chung
    private var groupId: Long = 0L // khác 0: đang ở nhóm chat

    /** Đích gửi tin: null = phòng chung, tên người = nhắn riêng, "#group:<id>" = nhóm. */
    private val sendTarget: String?
        get() = if (groupId != 0L) SocketManager.groupTarget(groupId) else dmTarget

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        currentUserId = intent.getLongExtra("USER_ID", -1L)
        currentUsername = intent.getStringExtra("USERNAME") ?: ""
        currentRoomId = intent.getLongExtra("ROOM_ID", 1L)
        targetUserId = intent.getLongExtra("TARGET_USER_ID", -1L)
        groupId = intent.getLongExtra("GROUP_ID", 0L)

        if (currentUserId == -1L || currentUsername.isEmpty()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // Ở chế độ edge-to-edge, adjustResize không tự đẩy giao diện nữa:
            // lấy chiều cao bàn phím (ime) làm khoảng trống phía dưới để ô nhập nằm trên bàn phím
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, maxOf(systemBars.bottom, ime.bottom))
            if (insets.isVisible(WindowInsetsCompat.Type.ime())) scrollToBottom()
            insets
        }

        dbHelper = ChatDBHelper(this)
        SocketManager.connect(this)

        // Phân biệt phòng chat nhóm "Phòng hoạt động chung" (ID=1), nhóm chat và phòng chat riêng 1-1
        if (groupId != 0L) {
            currentRoomId = SocketManager.groupRoomId(groupId)
        } else if (targetUserId != -1L && targetUserId != currentUserId) {
            currentRoomId = dbHelper.getOrCreatePrivateRoomId(currentUserId, targetUserId)
            // Tên người nhận dùng để server chuyển tin nhắn riêng tới đúng máy
            dmTarget = intent.getStringExtra("ROOM_NAME")
        }

        val tvChatTitle: TextView = findViewById(R.id.tvChatTitle)
        val layoutBottomInput: LinearLayout = findViewById(R.id.layoutBottomInput)
        val roomName = intent.getStringExtra("ROOM_NAME")


        if (!roomName.isNullOrEmpty()) {
            tvChatTitle.text = roomName
            // Ảnh đại diện của người đang nhắn riêng
            if (dmTarget != null) {
                AvatarLoader.load(findViewById(R.id.imgChatAvatar), roomName, SocketManager.avatarVersionOf(roomName))
            } else if (groupId != 0L) {
                findViewById<android.widget.ImageView>(R.id.imgChatAvatar).setImageResource(R.drawable.ic_group)
                findViewById<View>(R.id.viewChatOnline)?.visibility = View.GONE
            }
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

        adapter = MessageAdapter(
            messageList,
            isInvitePending = { id -> SocketManager.invites.any { it.id == id && it.expiresAt > System.currentTimeMillis() } },
            onInviteAnswer = { id, accept -> answerInvite(id, accept) }
        )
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

        if (groupId != 0L) {
            // Nhóm: không gọi điện; nút đầu tiên mở menu nhóm (thành viên, mời thêm, rời nhóm)
            btnVideoCall.visibility = View.GONE
            btnAudioCall.setImageResource(R.drawable.ic_friends)
            btnAudioCall.contentDescription = "Thành viên nhóm"
            btnAudioCall.setOnClickListener { showGroupMenu() }
            tvChatTitle.setOnClickListener { showGroupMenu() }
            updateGroupSubtitle()
        } else {
            btnAudioCall.setOnClickListener { startCall(video = false) }
            btnVideoCall.setOnClickListener { startCall(video = true) }
        }

        // Nút "+": chọn ảnh hoặc GIF trong máy để gửi
        findViewById<ImageButton>(R.id.btnAdd).setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        btnSend.setOnClickListener {
            val text = etMessage.text.toString().trim()
            if (text.isNotEmpty()) {
                // Tin vào hàng chờ trong SQLite trước (hiện "Đang chờ gửi"), có mạng thì gửi ngay.
                // Khi server lưu xong và gửi lại, tin được đánh dấu là đã gửi.
                val sentNow = SocketManager.sendMessage(sendTarget, text)
                etMessage.text.clear()
                loadMessages()
                scrollToBottom()
                if (!sentNow) {
                    Toast.makeText(
                        this,
                        "Đang mất kết nối, tin sẽ tự gửi khi có mạng",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        // Ảnh vào hàng chờ giống tin chữ: hiện "Đang chờ gửi..." rồi tự gửi khi có mạng
        SocketManager.sendImage(this, sendTarget, uri) { sentNow, error ->
            if (error != null) {
                Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
                return@sendImage
            }
            loadMessages()
            scrollToBottom()
            if (!sentNow) {
                Toast.makeText(this, "Đang mất kết nối, ảnh sẽ tự gửi khi có mạng", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Gọi thoại / video cho người đang nhắn riêng (phòng chung thì không gọi được)
    private fun startCall(video: Boolean) {
        val target = dmTarget
        if (target == null) {
            Toast.makeText(this, "Chỉ gọi được khi nhắn riêng với một người", Toast.LENGTH_SHORT).show()
            return
        }
        if (!SocketManager.isConnected()) {
            Toast.makeText(this, "Đang mất kết nối server, chưa gọi được", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(this, CallActivity::class.java).apply {
            putExtra(CallActivity.EXTRA_PEER, target)
            putExtra(CallActivity.EXTRA_VIDEO, video)
            putExtra(CallActivity.EXTRA_IS_CALLER, true)
        })
    }

    private fun initSocket() {
        SocketManager.connect(this)
    }

    override fun onResume() {
        super.onResume()
        // Tin nhắn nhận được khi đang ở màn hình khác đã được lưu vào SQLite
        loadMessages()

        // So sánh theo tên người dùng: id trong SQLite mỗi máy khác nhau nên không dùng được
        SocketManager.setMessageListener { msg ->
            // msg == null: vừa nhận bù nhiều tin cùng lúc, tải lại cả phòng
            if (msg == null) {
                loadMessages()
                scrollToBottom()
                return@setMessageListener
            }
            val belongsHere = when {
                groupId != 0L -> msg.roomType == "group" && msg.groupId == groupId
                dmTarget == null -> msg.roomType == "public"
                else -> msg.roomType == "dm" && msg.partner == dmTarget
            }
            if (!belongsHere) return@setMessageListener

            // Tải lại từ SQLite: tin mới, hoặc tin của mình vừa chuyển từ "Đang chờ gửi" sang đã gửi
            loadMessages()
            scrollToBottom()
        }
        // Lời mời / nhóm thay đổi: cập nhật nút trên lời mời, số thành viên; bị xoá khỏi nhóm thì thoát
        SocketManager.setUsersListener {
            if (groupId != 0L && SocketManager.groupById(groupId) == null && SocketManager.isConnected()) {
                Toast.makeText(this, "Bạn không còn ở trong nhóm này", Toast.LENGTH_SHORT).show()
                finish()
                return@setUsersListener
            }
            if (groupId != 0L) updateGroupSubtitle()
            loadMessages()
        }
    }

    // ================= NHÓM =================

    private fun updateGroupSubtitle() {
        val group = SocketManager.groupById(groupId) ?: return
        findViewById<TextView>(R.id.tvChatTitle).text = group.name
        findViewById<TextView>(R.id.tvChatStatus)?.text = "${group.members.size} thành viên"
    }

    private fun showGroupMenu() {
        val group = SocketManager.groupById(groupId)
        if (group == null) {
            Toast.makeText(this, "Bạn không còn ở trong nhóm này", Toast.LENGTH_SHORT).show()
            return
        }
        val members = group.members.joinToString("\n") { name ->
            "• " + name + (if (name == group.owner) " (người tạo)" else "") + (if (name == currentUsername) " (bạn)" else "")
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("${group.name} · ${group.members.size} thành viên")
            .setMessage(members)
            .setPositiveButton("Mời thêm người") { _, _ ->
                startActivity(Intent(this, CreateGroupActivity::class.java).apply {
                    putExtra("GROUP_ID", groupId)
                    putExtra("USER_ID", currentUserId)
                    putExtra("USERNAME", currentUsername)
                })
            }
            .setNegativeButton("Rời nhóm") { _, _ -> confirmLeave(group.name, group.members.size) }
            .setNeutralButton("Đóng", null)
            .show()
    }

    private fun confirmLeave(name: String, memberCount: Int) {
        val note = if (memberCount <= 1) "\n\nBạn là người cuối cùng: nhóm và toàn bộ tin nhắn sẽ bị xoá." else ""
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Rời nhóm")
            .setMessage("Rời khỏi nhóm \"$name\"?$note")
            .setPositiveButton("Rời nhóm") { _, _ ->
                SocketManager.leaveGroup(groupId) { res ->
                    if (res == null || !res.optBoolean("ok")) {
                        Toast.makeText(this, "Chưa kết nối được server", Toast.LENGTH_SHORT).show()
                        return@leaveGroup
                    }
                    Toast.makeText(this, "Đã rời nhóm", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
            .setNegativeButton("Không", null)
            .show()
    }

    /** Bấm Tham gia / Từ chối trên lời mời vào nhóm trong tin nhắn riêng. */
    private fun answerInvite(inviteId: Long, accept: Boolean) {
        val invite = SocketManager.invites.firstOrNull { it.id == inviteId }
        SocketManager.respondInvite(inviteId, accept) { res ->
            if (res == null || !res.optBoolean("ok")) {
                Toast.makeText(this, res?.optString("error") ?: "Chưa kết nối được server", Toast.LENGTH_SHORT).show()
                adapter.notifyDataSetChanged()
                return@respondInvite
            }
            adapter.notifyDataSetChanged()
            if (!accept) {
                Toast.makeText(this, "Đã từ chối lời mời", Toast.LENGTH_SHORT).show()
                return@respondInvite
            }
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
                putExtra("GROUP_ID", res.optLong("groupId"))
                putExtra("TARGET_USER_ID", -1L)
                putExtra("ROOM_NAME", invite?.groupName ?: "Nhóm")
            })
        }
    }

    private fun scrollToBottom() {
        if (!::adapter.isInitialized || adapter.itemCount == 0) return
        val rvMessages: RecyclerView = findViewById(R.id.rvMessages)
        rvMessages.smoothScrollToPosition(adapter.itemCount - 1)
    }

    override fun onPause() {
        SocketManager.setMessageListener(null)
        SocketManager.setUsersListener(null)
        super.onPause()
    }

    private fun loadMessages() {
        messageList.clear()
        val rawMessages = dbHelper.getMessages(currentRoomId)
        for (item in rawMessages) {
            val sender = item[0]
            val content = item[1]
            val createdAt = item[4] ?: ""

            val isPending = item.getOrNull(5) == "1"
            val imageRef = if (item[2] == "image") item[3] else null
            val inviteId = if (item[2] == "group_invite") item[3]?.toLongOrNull() ?: 0L else 0L
            val timeFormatted = if (isPending) "Đang chờ gửi..." else formatTime(createdAt)
            val isMe = (sender == currentUsername)
            messageList.add(
                ChatMessage(
                    senderName = sender,
                    content = content,
                    timestamp = timeFormatted,
                    isSentByMe = isMe,
                    imageRef = imageRef,
                    messageType = item[2] ?: "text",
                    inviteId = inviteId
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
