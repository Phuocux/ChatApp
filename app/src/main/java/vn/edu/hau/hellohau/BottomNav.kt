package vn.edu.hau.hellohau

import android.app.Activity
import android.content.Intent
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import vn.edu.hau.hellohau.socket.SocketManager

/** Thanh menu dưới cùng dùng chung: Chat, Bạn bè, Thông báo (chuông), Cá nhân. */
object BottomNav {

    enum class Tab { CHAT, FRIENDS, NOTICE, PROFILE }

    fun setup(activity: Activity, current: Tab) {
        bind(activity, R.id.btnNavChat, current, Tab.CHAT, HomeActivity::class.java)
        bind(activity, R.id.btnNavFriends, current, Tab.FRIENDS, FriendsActivity::class.java)
        bind(activity, R.id.btnNavNotice, current, Tab.NOTICE, NoticeActivity::class.java)
        bind(activity, R.id.btnNavProfile, current, Tab.PROFILE, ProfileActivity::class.java)
        updateBadge(activity)
    }

    private fun bind(activity: Activity, id: Int, current: Tab, tab: Tab, target: Class<out Activity>) {
        val button = activity.findViewById<ImageButton>(id) ?: return
        button.setOnClickListener {
            if (tab == current) return@setOnClickListener
            val intent = Intent(activity, target).apply {
                putExtra("USER_ID", activity.intent.getLongExtra("USER_ID", 1L))
                putExtra("USERNAME", activity.intent.getStringExtra("USERNAME"))
                // Về màn Chat thì dùng lại màn Home đang có, không mở chồng thêm
                if (tab == Tab.CHAT) flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            activity.startActivity(intent)
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
            // Giữ Home ở dưới cùng, các tab khác thay thế nhau
            if (current != Tab.CHAT) activity.finish()
        }
    }

    /** Số trên chuông: lời mời kết bạn + lời mời vào nhóm đang chờ. */
    fun updateBadge(activity: Activity) {
        val badge = activity.findViewById<TextView>(R.id.tvNoticeBadge) ?: return
        val count = SocketManager.noticeCount()
        badge.visibility = if (count > 0) View.VISIBLE else View.GONE
        badge.text = if (count > 9) "9+" else count.toString()
    }
}
