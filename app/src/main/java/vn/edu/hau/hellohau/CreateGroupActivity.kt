package vn.edu.hau.hellohau

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.socket.AvatarLoader
import vn.edu.hau.hellohau.socket.SocketManager

/**
 * Tạo nhóm mới, hoặc mời thêm người vào nhóm đang có (khi có GROUP_ID).
 * Chọn được cả bạn bè lẫn người chưa kết bạn; mỗi người được chọn nhận một lời mời
 * (hiện trong tin nhắn riêng và mục Thông báo, hết hạn sau 3 ngày).
 */
class CreateGroupActivity : AppCompatActivity() {

    private var groupId = 0L // 0 = tạo nhóm mới
    private val selected = linkedSetOf<String>()
    private val shown = mutableListOf<SocketManager.RemoteUser>()
    private lateinit var etSearch: EditText
    private lateinit var tvSelected: TextView
    private lateinit var adapter: PickAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.create_group)
        val bottom = findViewById<View>(R.id.layoutGroupBottom)
        val bottomPadding = bottom.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.mainCreateGroup)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, 0)
            // Nút dưới cùng nằm trên thanh điều hướng / bàn phím, nền trắng kéo xuống tận đáy
            bottom.setPadding(bottom.paddingLeft, bottom.paddingTop, bottom.paddingRight, bottomPadding + bars.bottom)
            insets
        }
        SocketManager.connect(this)

        groupId = intent.getLongExtra("GROUP_ID", 0L)
        val etName = findViewById<EditText>(R.id.etGroupName)
        val btnDone = findViewById<Button>(R.id.btnCreateGroupDone)
        etSearch = findViewById(R.id.etSearchUser)
        tvSelected = findViewById(R.id.tvSelected)

        if (groupId != 0L) {
            val group = SocketManager.groupById(groupId)
            findViewById<TextView>(R.id.tvGroupTitle).text = "Mời vào nhóm ${group?.name ?: ""}"
            findViewById<TextView>(R.id.tvGroupSubtitle).text = "${group?.members?.size ?: 0} thành viên · chọn người để mời thêm"
            etName.visibility = View.GONE
            btnDone.text = "Gửi lời mời"
        }

        findViewById<ImageButton>(R.id.btnBackGroup).setOnClickListener { finish() }

        adapter = PickAdapter()
        findViewById<RecyclerView>(R.id.rvPickUsers).adapter = adapter
        etSearch.doAfterTextChanged { refresh() }

        btnDone.setOnClickListener {
            if (groupId == 0L) create(etName.text.toString().trim()) else invite()
        }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        SocketManager.setUsersListener { refresh() }
    }

    override fun onPause() {
        SocketManager.setUsersListener(null)
        super.onPause()
    }

    private fun create(name: String) {
        if (name.isEmpty()) {
            Toast.makeText(this, "Vui lòng đặt tên nhóm", Toast.LENGTH_SHORT).show()
            return
        }
        SocketManager.createGroup(name, selected.toList()) { res ->
            if (res == null || !res.optBoolean("ok")) {
                Toast.makeText(this, res?.optString("error") ?: "Chưa kết nối được server", Toast.LENGTH_SHORT).show()
                return@createGroup
            }
            val invited = res.optInt("invited")
            Toast.makeText(
                this,
                if (invited > 0) "Đã tạo nhóm và gửi lời mời tới $invited người" else "Đã tạo nhóm",
                Toast.LENGTH_SHORT
            ).show()
            // Mở luôn khung chat của nhóm mới
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra("USER_ID", intent.getLongExtra("USER_ID", 1L))
                putExtra("USERNAME", intent.getStringExtra("USERNAME"))
                putExtra("GROUP_ID", res.optLong("groupId"))
                putExtra("TARGET_USER_ID", -1L)
                putExtra("ROOM_NAME", name)
            })
            finish()
        }
    }

    private fun invite() {
        if (selected.isEmpty()) {
            Toast.makeText(this, "Hãy chọn ít nhất một người", Toast.LENGTH_SHORT).show()
            return
        }
        SocketManager.inviteToGroup(groupId, selected.toList()) { res ->
            if (res == null || !res.optBoolean("ok")) {
                Toast.makeText(this, res?.optString("error") ?: "Chưa kết nối được server", Toast.LENGTH_SHORT).show()
                return@inviteToGroup
            }
            val invited = res.optInt("invited")
            Toast.makeText(
                this,
                if (invited > 0) "Đã gửi lời mời tới $invited người" else "Những người này đã ở trong nhóm hoặc đã được mời",
                Toast.LENGTH_SHORT
            ).show()
            finish()
        }
    }

    /** Bạn bè lên đầu, rồi tới người khác; bỏ người đã ở trong nhóm. */
    private fun refresh() {
        val members = SocketManager.groupById(groupId)?.members.orEmpty().toSet()
        val query = etSearch.text.toString().trim()
        shown.clear()
        shown += SocketManager.users
            .filter { it.username !in members }
            .filter { query.isEmpty() || it.username.contains(query, ignoreCase = true) }
            .sortedWith(compareBy({ it.friendship != "accepted" }, { it.username.lowercase() }))
        adapter.notifyDataSetChanged()
        tvSelected.text = if (selected.isEmpty()) "Chưa chọn ai · bấm vào một người để chọn"
        else "Đã chọn ${selected.size} người: ${selected.joinToString(", ")}"
        findViewById<Button>(R.id.btnCreateGroupDone).let { btn ->
            val base = if (groupId == 0L) "Tạo nhóm" else "Gửi lời mời"
            btn.text = if (selected.isEmpty()) base else "$base (${selected.size})"
        }
    }

    private inner class PickAdapter : RecyclerView.Adapter<PickAdapter.Holder>() {
        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val name: TextView = v.findViewById(R.id.tvPickName)
            val status: TextView = v.findViewById(R.id.tvPickStatus)
            val online: View = v.findViewById(R.id.viewPickOnline)
            val avatar: ImageView = v.findViewById(R.id.imgPickAvatar)
            val check: ImageView = v.findViewById(R.id.ivPickCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_pick_user, parent, false))

        override fun getItemCount() = shown.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val u = shown[position]
            h.name.text = u.username
            h.status.text = (if (u.friendship == "accepted") "Bạn bè" else "Người lạ") +
                (if (u.online) " · Đang hoạt động" else "")
            h.online.visibility = if (u.online) View.VISIBLE else View.GONE
            AvatarLoader.load(h.avatar, u.username, u.avatarVersion)
            val isSelected = u.username in selected
            // Ô tròn: xanh có dấu ✓ khi đã chọn
            h.check.setBackgroundResource(if (isSelected) R.drawable.bg_check_on else R.drawable.bg_check_off)
            if (isSelected) h.check.setImageResource(R.drawable.ic_check) else h.check.setImageDrawable(null)
            h.itemView.setOnClickListener {
                if (!selected.remove(u.username)) selected.add(u.username)
                refresh()
            }
        }
    }
}
