package vn.edu.hau.hellohau.socket

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import vn.edu.hau.hellohau.MainActivity
import vn.edu.hau.hellohau.R
import vn.edu.hau.hellohau.DataBase.ChatDBHelper

/**
 * Thông báo tin nhắn mới khi app chạy nền hoặc đang ở màn hình khác.
 * Mỗi cuộc trò chuyện một thông báo; bấm vào mở đúng cuộc trò chuyện đó.
 */
object ChatNotifier {

    const val CHANNEL_MESSAGES = "messages"
    const val CHANNEL_SERVICE = "connection"

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "Tin nhắn mới", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Thông báo khi có tin nhắn mới"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "Giữ kết nối", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Giữ kết nối với server để nhận tin khi app chạy nền"
                setShowBadge(false)
            }
        )
    }

    private fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Nội dung ngắn của tin để hiện trong thông báo / danh sách trò chuyện. */
    fun preview(messageType: String, content: String): String = when (messageType) {
        "image" -> if (content == "[GIF]") "Đã gửi một GIF" else "Đã gửi một ảnh"
        "video" -> "Đã gửi một video"
        "file" -> "Đã gửi tệp $content"
        else -> content
    }

    fun showMessage(context: Context, me: String, msg: SocketManager.IncomingMessage) {
        if (!canNotify(context)) return
        createChannels(context)
        val key = msg.roomKey(me)
        val title: String
        val body: String
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            val db = ChatDBHelper(context)
            putExtra("USER_ID", db.getOrCreateUserId(me))
            putExtra("USERNAME", me)
            putExtra("ROOM_ID", SocketManager.PUBLIC_ROOM_ID)
            when (msg.roomType) {
                "dm" -> {
                    putExtra("ROOM_NAME", msg.partner)
                    putExtra("TARGET_USER_ID", db.getOrCreateUserId(msg.partner))
                }
                "group" -> {
                    putExtra("ROOM_NAME", SocketManager.groupById(msg.groupId)?.name ?: "Nhóm")
                    putExtra("GROUP_ID", msg.groupId)
                    putExtra("TARGET_USER_ID", -1L)
                }
                else -> {
                    putExtra("ROOM_NAME", "Phòng hoạt động chung")
                    putExtra("TARGET_USER_ID", -1L)
                }
            }
        }
        val text = preview(msg.messageType, msg.message)
        when (msg.roomType) {
            "dm" -> {
                title = msg.senderName
                body = text
            }
            "group" -> {
                title = SocketManager.groupById(msg.groupId)?.name ?: "Nhóm chat"
                body = "${msg.senderName}: $text"
            }
            else -> {
                title = "Phòng hoạt động chung"
                body = "${msg.senderName}: $text"
            }
        }
        val pending = PendingIntent.getActivity(
            context, key.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_chat_bubble)
            .setColor(ContextCompat.getColor(context, R.color.brand_primary))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(key.hashCode(), notification)
        } catch (e: SecurityException) {
            // Người dùng đã tắt quyền thông báo
        }
    }

    /** Xoá thông báo của một cuộc trò chuyện khi đã mở nó. */
    fun clear(context: Context, roomKey: String) {
        NotificationManagerCompat.from(context).cancel(roomKey.hashCode())
    }
}
