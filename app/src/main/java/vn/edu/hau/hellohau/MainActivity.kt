package vn.edu.hau.hellohau

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import vn.edu.hau.hellohau.DataBase.ChatDBHelper
import vn.edu.hau.hellohau.media.FileOpener
import vn.edu.hau.hellohau.media.ImageViewerActivity
import vn.edu.hau.hellohau.media.VideoPlayerActivity
import vn.edu.hau.hellohau.socket.AvatarLoader
import vn.edu.hau.hellohau.socket.ChatNotifier
import vn.edu.hau.hellohau.socket.SocketManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PAGE = 30 // số tin tải mỗi lần
        private const val TYPING_TIMEOUT_MS = 6000L
    }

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

    /** Khoá cuộc trò chuyện (giống server), để lọc sự kiện đang gõ / đã xem. */
    private val roomKey: String
        get() = SocketManager.roomKeyOf(sendTarget)

    private lateinit var rvMessages: RecyclerView
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var etMessage: EditText
    private val handler = Handler(Looper.getMainLooper())

    // Phân trang: đang hiện `pageSize` tin mới nhất trên máy; cuộn lên thì tăng thêm 30
    private var pageSize = PAGE
    private var loadingOlder = false
    private var noMoreOnServer = false

    // Đã xem: tên -> id tin cuối người đó đã xem
    private var reads: MutableMap<String, Long> = mutableMapOf()

    // Đang soạn tin: tên -> lúc nhận được tín hiệu
    private val typingUsers = linkedMapOf<String, Long>()
    private var typingSent = false
    private var lastTypingSentAt = 0L
    private val stopTyping = Runnable { sendTypingStopped() }

    // Đang sửa tin này (null = gửi tin mới)
    private var editing: ChatMessage? = null

    // Ảnh vừa chụp bằng camera
    private var cameraUri: Uri? = null
    private var resumed = false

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

        val inputBar = findViewById<View>(R.id.layoutBottomInput)
        val inputPadding = inputBar.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // Ở chế độ edge-to-edge, adjustResize không tự đẩy giao diện nữa:
            // lấy chiều cao bàn phím (ime) làm khoảng trống dưới ô nhập để ô nhập nằm trên bàn phím
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, 0)
            inputBar.setPadding(
                inputBar.paddingLeft, inputBar.paddingTop, inputBar.paddingRight,
                inputPadding + maxOf(systemBars.bottom, ime.bottom)
            )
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

        setupHeader()

        rvMessages = findViewById(R.id.rvMessages)
        etMessage = findViewById(R.id.etMessage)

        adapter = MessageAdapter(
            messageList,
            isInvitePending = { id -> SocketManager.invites.any { it.id == id && it.expiresAt > System.currentTimeMillis() } },
            onInviteAnswer = { id, accept -> answerInvite(id, accept) },
            onMediaClick = { openMedia(it) },
            onMessageLongClick = { showMessageActions(it) },
            onFailedClick = { showMessageActions(it) },
            showSenderNames = dmTarget == null
        )
        layoutManager = LinearLayoutManager(this)
        layoutManager.stackFromEnd = true
        rvMessages.layoutManager = layoutManager
        rvMessages.adapter = adapter
        rvMessages.itemAnimator = null // tải lại danh sách không bị nháy

        // Cuộn lên gần đầu: tải thêm tin cũ. Cách xa cuối: hiện nút cuộn xuống.
        val btnScrollDown = findViewById<ImageButton>(R.id.btnScrollDown)
        rvMessages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy < 0 && layoutManager.findFirstVisibleItemPosition() <= 3) loadOlder()
                val farFromEnd = layoutManager.findLastVisibleItemPosition() < adapter.itemCount - 4
                btnScrollDown.visibility = if (farFromEnd) View.VISIBLE else View.GONE
            }
        })
        btnScrollDown.setOnClickListener {
            rvMessages.scrollToPosition(adapter.itemCount - 1)
            btnScrollDown.visibility = View.GONE
        }

        // Tải tin nhắn từ SQLite của phòng tương ứng
        loadMessages(scrollToEnd = true)
        // Phòng ít tin (chưa cuộn được): hỏi server xem còn tin cũ hơn không
        if (dbHelper.countMessages(currentRoomId) < PAGE) loadOlder()

        setupInput()
        setupSearch()
    }

    // ================= THANH TRÊN CÙNG =================

    private fun setupHeader() {
        val tvChatTitle: TextView = findViewById(R.id.tvChatTitle)
        val avatar: ImageView = findViewById(R.id.imgChatAvatar)
        val btnAudioCall: ImageButton = findViewById(R.id.btnAudioCall)
        val btnVideoCall: ImageButton = findViewById(R.id.btnVideoCall)
        val roomName = intent.getStringExtra("ROOM_NAME")

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        when {
            groupId != 0L -> {
                tvChatTitle.text = roomName ?: "Nhóm"
                avatar.setImageResource(R.drawable.ic_group)
                // Nhóm: không gọi điện; nút đầu tiên mở menu nhóm (thành viên, mời thêm, rời nhóm)
                btnVideoCall.visibility = View.GONE
                btnAudioCall.setImageResource(R.drawable.ic_friends)
                btnAudioCall.contentDescription = "Thành viên nhóm"
                btnAudioCall.setOnClickListener { showGroupMenu() }
            }
            dmTarget != null -> {
                tvChatTitle.text = dmTarget
                AvatarLoader.load(avatar, dmTarget!!, SocketManager.avatarVersionOf(dmTarget!!))
                btnAudioCall.setOnClickListener { startCall(video = false) }
                btnVideoCall.setOnClickListener { startCall(video = true) }
            }
            else -> {
                tvChatTitle.text = "Phòng hoạt động chung"
                avatar.setImageResource(R.drawable.ic_group)
                btnAudioCall.visibility = View.GONE
                btnVideoCall.visibility = View.GONE
            }
        }
        // Bấm vào tên / ảnh đại diện: bảng "File phương tiện và file" của đoạn chat
        val openFiles = View.OnClickListener {
            ChatFilesSheet(
                this, sendTarget, currentRoomId, currentUsername, tvChatTitle.text.toString(), dbHelper,
                onMembers = if (groupId != 0L) ({ showGroupMenu() }) else null
            ).show()
        }
        findViewById<View>(R.id.layoutTitle).setOnClickListener(openFiles)
        avatar.setOnClickListener(openFiles)
        updateHeaderStatus()
    }

    /** Dòng trạng thái dưới tên: đang hoạt động / hoạt động X phút trước / đang soạn tin / số thành viên. */
    private fun updateHeaderStatus() {
        val tvStatus = findViewById<TextView>(R.id.tvChatStatus)
        val dot = findViewById<View>(R.id.viewChatOnline)
        val onlineCount = SocketManager.users.count { it.online }
        val target = dmTarget
        when {
            groupId != 0L -> {
                val group = SocketManager.groupById(groupId)
                if (group != null) {
                    findViewById<TextView>(R.id.tvChatTitle).text = group.name
                    val online = group.members.count { name ->
                        name == currentUsername || SocketManager.userByName(name)?.online == true
                    }
                    tvStatus.text = "${group.members.size} thành viên · $online đang online"
                }
                dot.visibility = View.GONE
            }
            target != null -> {
                val user = SocketManager.userByName(target)
                val typing = typingUsers.isNotEmpty()
                dot.visibility = if (user?.online == true) View.VISIBLE else View.GONE
                tvStatus.text = when {
                    typing -> "đang soạn tin..."
                    user == null -> ""
                    user.online -> "Đang hoạt động"
                    user.lastSeen > 0 -> "Hoạt động ${relativeTime(user.lastSeen)}"
                    else -> "Không hoạt động"
                }
            }
            else -> {
                dot.visibility = View.GONE
                tvStatus.text = "${onlineCount + 1} người đang online"
            }
        }
        if (!SocketManager.isConnected()) tvStatus.text = "Đang kết nối lại..."
    }

    private fun relativeTime(time: Long): String {
        val minutes = (System.currentTimeMillis() - time) / 60000
        return when {
            minutes < 1 -> "vừa xong"
            minutes < 60 -> "$minutes phút trước"
            minutes < 24 * 60 -> "${minutes / 60} giờ trước"
            else -> "${minutes / (24 * 60)} ngày trước"
        }
    }

    // Cập nhật "hoạt động X phút trước" và bỏ "đang soạn tin" đã quá lâu
    private val ticker = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (typingUsers.values.removeAll { now - it > TYPING_TIMEOUT_MS }) updateTypingUi()
            updateHeaderStatus()
            handler.postDelayed(this, 2000)
        }
    }

    // ================= Ô NHẬP TIN =================

    private fun setupInput() {
        val btnSend: ImageButton = findViewById(R.id.btnSend)

        // Nút đính kèm: bảng chọn Ảnh / Video / Tệp / Chụp ảnh
        findViewById<ImageButton>(R.id.btnAdd).setOnClickListener { showAttachSheet() }
        findViewById<ImageButton>(R.id.btnCamera).setOnClickListener { takePhoto() }
        findViewById<ImageButton>(R.id.btnEditCancel).setOnClickListener { cancelEdit() }

        // Báo "đang soạn tin" cho người kia, tự tắt sau 4 giây không gõ
        etMessage.doAfterTextChanged { text ->
            if (editing != null) return@doAfterTextChanged
            if (text.isNullOrBlank()) {
                sendTypingStopped()
                return@doAfterTextChanged
            }
            val now = System.currentTimeMillis()
            if (!typingSent || now - lastTypingSentAt > 3000) {
                SocketManager.sendTyping(sendTarget, true)
                typingSent = true
                lastTypingSentAt = now
            }
            handler.removeCallbacks(stopTyping)
            handler.postDelayed(stopTyping, 4000)
        }

        btnSend.setOnClickListener {
            val text = etMessage.text.toString().trim()
            if (text.isEmpty()) return@setOnClickListener
            val edit = editing
            if (edit != null) {
                SocketManager.editMessage(edit.serverId, text) { error ->
                    if (error != null) {
                        Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
                    } else {
                        cancelEdit()
                    }
                }
                return@setOnClickListener
            }
            sendTypingStopped()
            // Tin vào hàng chờ trong SQLite trước (hiện "Đang gửi..."), có mạng thì gửi ngay.
            // Khi server lưu xong và gửi lại, tin được đánh dấu là đã gửi.
            val sentNow = SocketManager.sendMessage(sendTarget, text)
            etMessage.text.clear()
            loadMessages(scrollToEnd = true)
            if (!sentNow) {
                Toast.makeText(this, "Đang mất kết nối, tin sẽ tự gửi khi có mạng", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun sendTypingStopped() {
        handler.removeCallbacks(stopTyping)
        if (typingSent) {
            SocketManager.sendTyping(sendTarget, false)
            typingSent = false
        }
    }

    private fun updateTypingUi() {
        val layout = findViewById<View>(R.id.layoutTyping)
        val label = findViewById<TextView>(R.id.tvTyping)
        if (typingUsers.isEmpty()) {
            if (layout.visibility == View.VISIBLE) {
                layout.visibility = View.GONE
                listOf(R.id.dot1, R.id.dot2, R.id.dot3).forEach { findViewById<View>(it).clearAnimation() }
            }
        } else {
            val names = typingUsers.keys.toList()
            label.text = when {
                dmTarget != null -> "đang soạn tin"
                names.size == 1 -> "${names[0]} đang soạn tin"
                else -> "${names[0]} và ${names.size - 1} người khác đang soạn tin"
            }
            if (layout.visibility != View.VISIBLE) {
                layout.visibility = View.VISIBLE
                // 3 chấm nhấp nháy lần lượt
                listOf(R.id.dot1, R.id.dot2, R.id.dot3).forEachIndexed { i, id ->
                    findViewById<View>(id).startAnimation(AlphaAnimation(1f, 0.25f).apply {
                        duration = 450
                        startOffset = i * 150L
                        repeatMode = Animation.REVERSE
                        repeatCount = Animation.INFINITE
                    })
                }
            }
        }
        updateHeaderStatus()
    }

    // ================= SỬA / THU HỒI / SAO CHÉP =================

    private fun showMessageActions(m: ChatMessage) {
        if (m.messageType == "system" || m.messageType == "date" || m.recalled) return
        val sheet = BottomSheetDialog(this, R.style.RoundedBottomSheet)
        val view = LayoutInflater.from(this).inflate(R.layout.bottom_sheet_message_actions, null)
        sheet.setContentView(view)

        view.findViewById<TextView>(R.id.tvActionPreview).text = when (m.messageType) {
            "image" -> "🖼 Ảnh"
            "video" -> "🎬 Video"
            "file" -> "📎 ${m.content}"
            else -> m.content
        }
        val mine = m.isSentByMe
        val sent = m.serverId > 0
        fun action(id: Int, visible: Boolean, run: () -> Unit) {
            val v = view.findViewById<View>(id)
            v.visibility = if (visible) View.VISIBLE else View.GONE
            v.setOnClickListener {
                sheet.dismiss()
                run()
            }
        }
        action(R.id.actCopy, m.messageType == "text" || m.messageType == "file") {
            val cm = getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("tin nhắn", m.content))
            Toast.makeText(this, "Đã sao chép", Toast.LENGTH_SHORT).show()
        }
        action(R.id.actEdit, mine && sent && m.messageType == "text") { startEdit(m) }
        action(R.id.actRecall, mine && sent) { confirmRecall(m) }
        action(R.id.actRetry, mine && m.isFailed && m.clientId != null) {
            SocketManager.retryMessage(m.clientId!!)
            loadMessages()
        }
        action(R.id.actDelete, mine && m.isPending && m.clientId != null) {
            SocketManager.deletePending(m.clientId!!)
            loadMessages()
        }
        sheet.show()
    }

    private fun startEdit(m: ChatMessage) {
        editing = m
        sendTypingStopped()
        findViewById<View>(R.id.layoutEditBar).visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvEditPreview).text = m.content
        etMessage.setText(m.content)
        etMessage.setSelection(etMessage.text.length)
        etMessage.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(etMessage, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun cancelEdit() {
        if (editing == null) return
        editing = null
        findViewById<View>(R.id.layoutEditBar).visibility = View.GONE
        etMessage.text.clear()
    }

    private fun confirmRecall(m: ChatMessage) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Thu hồi tin nhắn")
            .setMessage("Tin nhắn sẽ bị thu hồi với mọi người trong cuộc trò chuyện.")
            .setPositiveButton("Thu hồi") { _, _ ->
                SocketManager.recallMessage(m.serverId) { error ->
                    if (error != null) Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    // ================= GỬI ẢNH / VIDEO / TỆP =================

    private fun showAttachSheet() {
        val sheet = BottomSheetDialog(this, R.style.RoundedBottomSheet)
        val view = LayoutInflater.from(this).inflate(R.layout.bottom_sheet_attach, null)
        sheet.setContentView(view)
        view.findViewById<View>(R.id.optImage).setOnClickListener {
            sheet.dismiss()
            pickImageLauncher.launch("image/*")
        }
        view.findViewById<View>(R.id.optVideo).setOnClickListener {
            sheet.dismiss()
            pickVideoLauncher.launch("video/*")
        }
        view.findViewById<View>(R.id.optFile).setOnClickListener {
            sheet.dismiss()
            // Chọn mọi loại file, app kiểm tra đuôi file trước khi gửi
            pickFileLauncher.launch(arrayOf("*/*"))
        }
        view.findViewById<View>(R.id.optCamera).setOnClickListener {
            sheet.dismiss()
            takePhoto()
        }
        sheet.show()
    }

    /** Kết quả chung khi cho ảnh / video / tệp vào hàng chờ gửi. */
    private fun afterQueued(sentNow: Boolean, error: String?) {
        if (error != null) {
            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            return
        }
        loadMessages(scrollToEnd = true)
        if (!sentNow) {
            Toast.makeText(this, "Đang mất kết nối, sẽ tự gửi khi có mạng", Toast.LENGTH_SHORT).show()
        }
    }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) SocketManager.sendImage(this, sendTarget, uri) { sentNow, error -> afterQueued(sentNow, error) }
    }

    private val pickVideoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) SocketManager.sendFile(this, sendTarget, uri, "video") { sentNow, error -> afterQueued(sentNow, error) }
    }

    private val pickFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) SocketManager.sendFile(this, sendTarget, uri, "file") { sentNow, error -> afterQueued(sentNow, error) }
    }

    private val takePictureLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = cameraUri
        if (ok && uri != null) SocketManager.sendImage(this, sendTarget, uri) { sentNow, error -> afterQueued(sentNow, error) }
    }

    private val cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) takePhoto() else Toast.makeText(this, "Cần quyền camera để chụp ảnh", Toast.LENGTH_SHORT).show()
    }

    private fun takePhoto() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        val dir = File(cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "photo_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        cameraUri = uri
        try {
            takePictureLauncher.launch(uri)
        } catch (e: Exception) {
            Toast.makeText(this, "Không mở được camera", Toast.LENGTH_SHORT).show()
        }
    }

    /** Bấm vào ảnh: xem toàn màn hình. Video: phát trong app. Tệp: tải về và mở. */
    private fun openMedia(m: ChatMessage) {
        val ref = m.imageRef ?: return
        when (m.messageType) {
            "image" -> startActivity(Intent(this, ImageViewerActivity::class.java).apply {
                putExtra(ImageViewerActivity.EXTRA_REF, ref)
                putExtra(ImageViewerActivity.EXTRA_TITLE, if (m.isSentByMe) "Bạn" else m.senderName)
                putExtra(ImageViewerActivity.EXTRA_SUBTITLE, m.timestamp)
            })
            "video" -> startActivity(Intent(this, VideoPlayerActivity::class.java).apply {
                putExtra(VideoPlayerActivity.EXTRA_REF, ref)
                putExtra(VideoPlayerActivity.EXTRA_TITLE, if (m.isSentByMe) "Bạn" else m.senderName)
            })
            "file" -> FileOpener.open(this, ref, m.content)
        }
    }

    // ================= TÌM KIẾM =================

    private fun setupSearch() {
        val layoutSearch = findViewById<View>(R.id.layoutSearch)
        val etSearch = findViewById<EditText>(R.id.etSearchMessage)
        val imm = getSystemService(InputMethodManager::class.java)
        findViewById<ImageButton>(R.id.btnSearch).setOnClickListener {
            layoutSearch.visibility = View.VISIBLE
            etSearch.requestFocus()
            imm.showSoftInput(etSearch, InputMethodManager.SHOW_IMPLICIT)
        }
        findViewById<ImageButton>(R.id.btnSearchClose).setOnClickListener {
            etSearch.text.clear()
            layoutSearch.visibility = View.GONE
            imm.hideSoftInputFromWindow(etSearch.windowToken, 0)
        }
        etSearch.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                val query = etSearch.text.toString().trim()
                if (query.isNotEmpty()) {
                    imm.hideSoftInputFromWindow(etSearch.windowToken, 0)
                    search(query)
                }
                true
            } else false
        }
    }

    private fun search(query: String) {
        SocketManager.searchMessages(sendTarget, query) { results ->
            if (results == null) {
                Toast.makeText(this, "Cần kết nối server để tìm kiếm", Toast.LENGTH_SHORT).show()
                return@searchMessages
            }
            val sheet = BottomSheetDialog(this, R.style.RoundedBottomSheet)
            val view = LayoutInflater.from(this).inflate(R.layout.bottom_sheet_search, null)
            sheet.setContentView(view)
            view.findViewById<TextView>(R.id.tvSearchTitle).text =
                if (results.isEmpty()) "Không tìm thấy tin nào có “$query”" else "${results.size} kết quả cho “$query”"
            val list = view.findViewById<LinearLayout>(R.id.layoutSearchResults)
            val format = SimpleDateFormat("HH:mm dd/MM/yyyy", Locale.getDefault())
            for (r in results) {
                val row = LayoutInflater.from(this).inflate(R.layout.item_search_result, list, false)
                row.findViewById<TextView>(R.id.tvResultSender).text = if (r.sender == currentUsername) "Bạn" else r.sender
                row.findViewById<TextView>(R.id.tvResultTime).text = format.format(Date(r.timestamp))
                row.findViewById<TextView>(R.id.tvResultText).text = if (r.messageType == "file") "📎 ${r.message}" else r.message
                row.setOnClickListener {
                    sheet.dismiss()
                    jumpTo(r.serverId)
                }
                list.addView(row)
            }
            sheet.show()
        }
    }

    /** Cuộn tới tin có id này trên server (tải thêm tin cũ nếu trên máy chưa có) và làm nổi tin đó. */
    private fun jumpTo(serverId: Long) {
        if (dbHelper.hasServerMessage(serverId)) {
            pageSize = maxOf(pageSize, dbHelper.countMessagesFrom(currentRoomId, serverId) + 5)
            loadMessages()
            val pos = messageList.indexOfFirst { it.serverId == serverId }
            if (pos < 0) return
            layoutManager.scrollToPositionWithOffset(pos, rvMessages.height / 3)
            rvMessages.post {
                rvMessages.findViewHolderForAdapterPosition(pos)?.itemView?.let { flash(it) }
            }
            return
        }
        SocketManager.loadHistory(sendTarget, dbHelper.oldestServerId(currentRoomId), sinceId = serverId) { count, _ ->
            if (count < 0) {
                Toast.makeText(this, "Chưa kết nối được server", Toast.LENGTH_SHORT).show()
            } else if (dbHelper.hasServerMessage(serverId)) {
                jumpTo(serverId)
            }
        }
    }

    private fun flash(view: View) {
        view.setBackgroundColor(ContextCompat.getColor(this, R.color.brand_soft))
        handler.postDelayed({ view.background = null }, 1500)
    }

    // ================= GỌI ĐIỆN =================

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

    // ================= VÒNG ĐỜI MÀN HÌNH =================

    override fun onResume() {
        super.onResume()
        resumed = true
        SocketManager.activeRoomKey = roomKey
        ChatNotifier.clear(this, roomKey)
        // Tin nhắn nhận được khi đang ở màn hình khác đã được lưu vào SQLite
        loadMessages()
        markRead()
        refreshReads()
        handler.post(ticker)

        // So sánh theo tên người dùng: id trong SQLite mỗi máy khác nhau nên không dùng được
        SocketManager.setMessageListener { msg ->
            // msg == null: vừa nhận bù nhiều tin cùng lúc, tải lại cả phòng
            if (msg == null) {
                loadMessages()
                markRead()
                return@setMessageListener
            }
            val belongsHere = when {
                groupId != 0L -> msg.roomType == "group" && msg.groupId == groupId
                dmTarget == null -> msg.roomType == "public"
                else -> msg.roomType == "dm" && msg.partner == dmTarget
            }
            if (!belongsHere) return@setMessageListener
            if (msg.isUpdate) {
                // Tin bị sửa / thu hồi: tải lại nhưng giữ nguyên vị trí đang xem
                loadMessages()
                if (editing?.serverId == msg.serverId && msg.message == "Tin nhắn đã được thu hồi") cancelEdit()
                return@setMessageListener
            }
            // Người kia vừa gửi tin thì thôi "đang soạn tin"
            if (typingUsers.remove(msg.senderName) != null) updateTypingUi()
            val nearEnd = layoutManager.findLastVisibleItemPosition() >= adapter.itemCount - 3
            loadMessages(scrollToEnd = nearEnd || msg.senderName == currentUsername)
            markRead()
        }
        // Lời mời / nhóm / người dùng thay đổi: cập nhật trạng thái; bị xoá khỏi nhóm thì thoát
        SocketManager.setUsersListener {
            if (groupId != 0L && SocketManager.groupById(groupId) == null && SocketManager.isConnected()) {
                Toast.makeText(this, "Bạn không còn ở trong nhóm này", Toast.LENGTH_SHORT).show()
                finish()
                return@setUsersListener
            }
            updateHeaderStatus()
            adapter.notifyDataSetChanged()
            refreshReads()
        }
        SocketManager.setTypingListener { key, from, typing ->
            if (key != roomKey || from == currentUsername) return@setTypingListener
            if (typing) typingUsers[from] = System.currentTimeMillis() else typingUsers.remove(from)
            updateTypingUi()
        }
        SocketManager.setReadListener { key, user, lastId ->
            if (key != roomKey || user == currentUsername) return@setReadListener
            reads[user] = maxOf(reads[user] ?: 0L, lastId)
            applyStatuses()
        }
    }

    override fun onPause() {
        resumed = false
        sendTypingStopped()
        handler.removeCallbacks(ticker)
        if (SocketManager.activeRoomKey == roomKey) SocketManager.activeRoomKey = null
        SocketManager.setMessageListener(null)
        SocketManager.setUsersListener(null)
        SocketManager.setTypingListener(null)
        SocketManager.setReadListener(null)
        super.onPause()
    }

    /** Báo đã xem tới tin mới nhất (cho người gửi thấy "Đã xem") và bỏ đếm tin chưa đọc. */
    private fun markRead() {
        if (!resumed) return
        val newest = dbHelper.newestServerId(currentRoomId)
        if (newest <= 0) return
        dbHelper.setLastRead(currentRoomId, newest)
        SocketManager.markRead(sendTarget, newest)
    }

    /** Hỏi server ai đã xem tới đâu. */
    private fun refreshReads() {
        if (dmTarget == null && groupId == 0L) return // phòng chung không hiện đã xem
        SocketManager.getReads(sendTarget) { result ->
            if (result == null) return@getReads
            reads = result.toMutableMap()
            applyStatuses()
        }
    }

    // ================= NHÓM =================

    /** Bảng thông tin nhóm: mời thêm người, danh sách thành viên (online, trưởng nhóm), rời nhóm. */
    private fun showGroupMenu() {
        val group = SocketManager.groupById(groupId)
        if (group == null) {
            Toast.makeText(this, "Bạn không còn ở trong nhóm này", Toast.LENGTH_SHORT).show()
            return
        }
        val sheet = BottomSheetDialog(this, R.style.RoundedBottomSheet)
        val view = LayoutInflater.from(this).inflate(R.layout.bottom_sheet_group, null)
        sheet.setContentView(view)

        val online = group.members.count { it == currentUsername || SocketManager.userByName(it)?.online == true }
        view.findViewById<TextView>(R.id.tvSheetGroupName).text = group.name
        view.findViewById<TextView>(R.id.tvSheetGroupInfo).text = "${group.members.size} thành viên · $online đang online"

        val list = view.findViewById<LinearLayout>(R.id.layoutSheetMembers)
        // Trưởng nhóm lên đầu, rồi tới mình, rồi người đang online
        val members = group.members.sortedWith(compareBy(
            { it != group.owner }, { it != currentUsername }, { SocketManager.userByName(it)?.online != true }, { it.lowercase() }
        ))
        for (name in members) {
            val row = LayoutInflater.from(this).inflate(R.layout.item_group_member, list, false)
            val user = SocketManager.userByName(name)
            val isOnline = name == currentUsername || user?.online == true
            row.findViewById<TextView>(R.id.tvMemberName).text = if (name == currentUsername) "$name (bạn)" else name
            row.findViewById<TextView>(R.id.tvMemberStatus).text = when {
                isOnline -> "Đang hoạt động"
                (user?.lastSeen ?: 0L) > 0 -> "Hoạt động ${relativeTime(user!!.lastSeen)}"
                else -> "Không hoạt động"
            }
            row.findViewById<View>(R.id.viewMemberOnline).visibility = if (isOnline) View.VISIBLE else View.GONE
            AvatarLoader.load(row.findViewById(R.id.imgMemberAvatar), name, SocketManager.avatarVersionOf(name))
            if (name == group.owner) {
                row.findViewById<TextView>(R.id.tvMemberRole).apply {
                    visibility = View.VISIBLE
                    text = "Trưởng nhóm"
                }
            }
            list.addView(row)
        }

        view.findViewById<View>(R.id.actInviteMembers).setOnClickListener {
            sheet.dismiss()
            startActivity(Intent(this, CreateGroupActivity::class.java).apply {
                putExtra("GROUP_ID", groupId)
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
            })
        }
        view.findViewById<View>(R.id.actLeaveGroup).setOnClickListener {
            sheet.dismiss()
            confirmLeave(group.name, group.members.size)
        }
        sheet.show()
    }

    private fun confirmLeave(name: String, memberCount: Int) {
        val note = if (memberCount <= 1) "\n\nBạn là người cuối cùng: nhóm và toàn bộ tin nhắn sẽ bị xoá." else ""
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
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
        rvMessages.scrollToPosition(adapter.itemCount - 1)
    }

    // ================= TẢI TIN NHẮN =================

    /** Cuộn lên đầu: hiện thêm 30 tin cũ trên máy, hết thì hỏi server. */
    private fun loadOlder() {
        if (loadingOlder) return
        val total = dbHelper.countMessages(currentRoomId)
        if (total > pageSize) {
            pageSize += PAGE
            loadMessages(keepPosition = true)
            return
        }
        if (noMoreOnServer) return
        loadingOlder = true
        val progress = findViewById<View>(R.id.progressOlder)
        progress.visibility = View.VISIBLE
        SocketManager.loadHistory(sendTarget, dbHelper.oldestServerId(currentRoomId)) { count, hasMore ->
            loadingOlder = false
            progress.visibility = View.GONE
            if (count < 0) return@loadHistory // mất kết nối, cuộn lên lần sau thử lại
            if (!hasMore) noMoreOnServer = true
            if (count > 0) {
                pageSize += count
                loadMessages(keepPosition = true)
            }
        }
    }

    /**
     * Đọc tin của phòng từ SQLite (tối đa pageSize tin mới nhất), chèn dòng ngăn cách theo ngày.
     * keepPosition: giữ nguyên tin đang xem (khi vừa thêm tin cũ ở đầu danh sách).
     */
    private fun loadMessages(scrollToEnd: Boolean = false, keepPosition: Boolean = false) {
        var anchorServerId = 0L
        var anchorOffset = 0
        if (keepPosition) {
            val first = layoutManager.findFirstVisibleItemPosition()
            if (first in messageList.indices) {
                // Lấy tin thật đầu tiên đang thấy (bỏ qua dòng ngày) làm mốc
                val anchor = (first until messageList.size).firstOrNull { messageList[it].serverId > 0 }
                if (anchor != null) {
                    anchorServerId = messageList[anchor].serverId
                    anchorOffset = layoutManager.findViewByPosition(anchor)?.top ?: 0
                }
            }
        }

        messageList.clear()
        var lastDate = ""
        for (item in dbHelper.getMessages(currentRoomId, pageSize)) {
            val sender = item[0]
            val createdAt = item[4] ?: ""
            val isPending = item.getOrNull(5) == "1"
            val type = item[2] ?: "text"
            val dateKey = if (isPending || createdAt.length < 10) today() else createdAt.substring(0, 10)
            if (dateKey != lastDate) {
                messageList.add(ChatMessage(senderName = "", content = dateLabel(dateKey), timestamp = "",
                    isSentByMe = false, messageType = "date", dateKey = dateKey))
                lastDate = dateKey
            }
            messageList.add(
                ChatMessage(
                    senderName = sender,
                    content = item[1] ?: "",
                    timestamp = formatTime(createdAt),
                    isSentByMe = sender == currentUsername,
                    imageRef = if (type in SocketManager.MEDIA_TYPES) item[3] else null,
                    messageType = type,
                    inviteId = if (type == "group_invite") item[3]?.toLongOrNull() ?: 0L else 0L,
                    serverId = item[6]?.toLongOrNull() ?: 0L,
                    clientId = item[11],
                    isPending = isPending,
                    isFailed = item[10] == "1",
                    edited = item[7] == "1",
                    recalled = item[8] == "1",
                    fileSize = item[9]?.toLongOrNull() ?: 0L,
                    dateKey = dateKey
                )
            )
        }
        // Tin liền nhau của cùng một người: tên ở tin đầu, ảnh đại diện ở tin cuối
        for (i in messageList.indices) {
            val m = messageList[i]
            if (m.messageType == "date" || m.messageType == "system") continue
            val prev = messageList.getOrNull(i - 1)
            val next = messageList.getOrNull(i + 1)
            m.showSender = prev == null || prev.senderName != m.senderName || prev.messageType in listOf("date", "system")
            m.showAvatar = next == null || next.senderName != m.senderName || next.messageType in listOf("date", "system")
        }
        applyStatuses(notify = false)
        adapter.notifyDataSetChanged()
        findViewById<View>(R.id.layoutEmpty).visibility = if (messageList.isEmpty()) View.VISIBLE else View.GONE

        when {
            keepPosition && anchorServerId > 0 -> {
                val pos = messageList.indexOfFirst { it.serverId == anchorServerId }
                if (pos >= 0) layoutManager.scrollToPositionWithOffset(pos, anchorOffset)
            }
            scrollToEnd -> scrollToBottom()
        }
    }

    /** Ghi "✓ Đã gửi" / "✓✓ Đã xem" dưới tin cuối cùng của mình đã lên server. */
    private fun applyStatuses(notify: Boolean = true) {
        messageList.forEach { it.statusText = "" }
        val last = messageList.lastOrNull { it.isSentByMe && it.serverId > 0 && !it.recalled }
        if (last != null) {
            val others = reads.filterKeys { it != currentUsername }
            last.statusText = when {
                dmTarget != null ->
                    if ((others[dmTarget] ?: 0L) >= last.serverId) "✓✓ Đã xem" else "✓ Đã gửi"
                groupId != 0L -> {
                    val seen = others.count { it.value >= last.serverId }
                    val memberCount = (SocketManager.groupById(groupId)?.members?.size ?: 1) - 1
                    when {
                        seen == 0 -> "✓ Đã gửi"
                        seen >= memberCount -> "✓✓ Mọi người đã xem"
                        else -> "✓✓ Đã xem bởi $seen người"
                    }
                }
                else -> "✓ Đã gửi"
            }
        }
        if (notify) adapter.notifyDataSetChanged()
    }

    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    /** "Hôm nay", "Hôm qua", "Thứ Hai, 14/12/2026". */
    private fun dateLabel(dateKey: String): String {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val date = try { format.parse(dateKey) } catch (e: Exception) { null } ?: return dateKey
        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        return when (dateKey) {
            today() -> "Hôm nay"
            format.format(yesterday.time) -> "Hôm qua"
            else -> {
                val cal = Calendar.getInstance().apply { time = date }
                val day = when (cal.get(Calendar.DAY_OF_WEEK)) {
                    Calendar.MONDAY -> "Thứ Hai"
                    Calendar.TUESDAY -> "Thứ Ba"
                    Calendar.WEDNESDAY -> "Thứ Tư"
                    Calendar.THURSDAY -> "Thứ Năm"
                    Calendar.FRIDAY -> "Thứ Sáu"
                    Calendar.SATURDAY -> "Thứ Bảy"
                    else -> "Chủ Nhật"
                }
                "$day, " + SimpleDateFormat("dd/MM/yyyy", Locale.US).format(date)
            }
        }
    }

    private fun formatTime(rawTimestamp: String): String = when {
        rawTimestamp.length >= 16 -> rawTimestamp.substring(11, 16)
        rawTimestamp.isNotEmpty() -> rawTimestamp
        else -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
    }
}
