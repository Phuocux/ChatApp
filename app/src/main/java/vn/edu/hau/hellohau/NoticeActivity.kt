package vn.edu.hau.hellohau

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.socket.AvatarLoader
import vn.edu.hau.hellohau.socket.SocketManager

/** Thông báo: lời mời kết bạn và lời mời vào nhóm, mỗi cái có nút Đồng ý / Từ chối. */
class NoticeActivity : AppCompatActivity() {

    private sealed class Notice {
        data class FriendRequest(val from: String, val avatarVersion: Long) : Notice()
        data class Invite(val invite: SocketManager.GroupInvite) : Notice()
    }

    private val notices = mutableListOf<Notice>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.notice)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.mainNotice)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        SocketManager.connect(this)
        findViewById<RecyclerView>(R.id.rvNotices).adapter = NoticeAdapter()
        BottomNav.setup(this, BottomNav.Tab.NOTICE)
    }

    override fun onResume() {
        super.onResume()
        load()
        SocketManager.setUsersListener { load() }
    }

    override fun onPause() {
        SocketManager.setUsersListener(null)
        super.onPause()
    }

    private fun load() {
        notices.clear()
        SocketManager.users.filter { it.friendship == "received_pending" }
            .forEach { notices += Notice.FriendRequest(it.username, it.avatarVersion) }
        val now = System.currentTimeMillis()
        SocketManager.invites.filter { it.expiresAt > now }.forEach { notices += Notice.Invite(it) }
        findViewById<RecyclerView>(R.id.rvNotices).adapter?.notifyDataSetChanged()
        findViewById<TextView>(R.id.tvNoticeEmpty).visibility = if (notices.isEmpty()) View.VISIBLE else View.GONE
        BottomNav.updateBadge(this)
    }

    private fun answerFriend(from: String, accept: Boolean) {
        if (!SocketManager.friendAction(from, if (accept) "accept" else "cancel")) {
            Toast.makeText(this, "Chưa kết nối được server", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, if (accept) "Đã kết bạn với $from" else "Đã từ chối lời mời của $from", Toast.LENGTH_SHORT).show()
    }

    private fun answerInvite(invite: SocketManager.GroupInvite, accept: Boolean) {
        SocketManager.respondInvite(invite.id, accept) { res ->
            if (res == null || !res.optBoolean("ok")) {
                Toast.makeText(this, res?.optString("error") ?: "Chưa kết nối được server", Toast.LENGTH_SHORT).show()
                return@respondInvite
            }
            if (!accept) {
                Toast.makeText(this, "Đã từ chối lời mời vào nhóm", Toast.LENGTH_SHORT).show()
                return@respondInvite
            }
            Toast.makeText(this, "Đã tham gia nhóm ${invite.groupName}", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra("USER_ID", intent.getLongExtra("USER_ID", 1L))
                putExtra("USERNAME", intent.getStringExtra("USERNAME"))
                putExtra("GROUP_ID", invite.groupId)
                putExtra("TARGET_USER_ID", -1L)
                putExtra("ROOM_NAME", invite.groupName)
            })
        }
    }

    /** "còn 2 ngày", "còn 5 giờ"... */
    private fun remaining(expiresAt: Long): String {
        val hours = (expiresAt - System.currentTimeMillis()) / 3_600_000
        return when {
            hours >= 24 -> "Hết hạn sau ${hours / 24} ngày" + (if (hours % 24 > 0) " ${hours % 24} giờ" else "")
            hours >= 1 -> "Hết hạn sau $hours giờ"
            else -> "Sắp hết hạn"
        }
    }

    private inner class NoticeAdapter : RecyclerView.Adapter<NoticeAdapter.Holder>() {
        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val img: ImageView = v.findViewById(R.id.imgNotice)
            val text: TextView = v.findViewById(R.id.tvNoticeText)
            val sub: TextView = v.findViewById(R.id.tvNoticeSub)
            val accept: Button = v.findViewById(R.id.btnNoticeAccept)
            val decline: Button = v.findViewById(R.id.btnNoticeDecline)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_notice, parent, false))

        override fun getItemCount() = notices.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            when (val n = notices[position]) {
                is Notice.FriendRequest -> {
                    AvatarLoader.load(h.img, n.from, n.avatarVersion)
                    h.text.text = "${n.from} đã gửi cho bạn lời mời kết bạn"
                    h.sub.text = "Lời mời kết bạn"
                    h.accept.text = "Đồng ý"
                    h.accept.setOnClickListener { answerFriend(n.from, true) }
                    h.decline.setOnClickListener { answerFriend(n.from, false) }
                }
                is Notice.Invite -> {
                    h.img.tag = null
                    h.img.setImageResource(R.drawable.ic_group)
                    h.text.text = "${n.invite.from} mời bạn tham gia nhóm \"${n.invite.groupName}\""
                    h.sub.text = remaining(n.invite.expiresAt)
                    h.accept.text = "Tham gia"
                    h.accept.setOnClickListener { answerInvite(n.invite, true) }
                    h.decline.setOnClickListener { answerInvite(n.invite, false) }
                }
            }
        }
    }
}
