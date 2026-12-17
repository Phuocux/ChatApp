package vn.edu.hau.hellohau.socket

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import vn.edu.hau.hellohau.LoginActivity
import vn.edu.hau.hellohau.R

/**
 * Dịch vụ chạy nền giữ kết nối Socket.IO, để vẫn nhận tin và hiện thông báo khi đã thoát app.
 * Android bắt buộc dịch vụ chạy nền phải có một thông báo cố định ("HelloHAU đang kết nối").
 * Bắt đầu sau khi đăng nhập (HomeActivity), dừng khi đăng xuất.
 */
class ChatService : Service() {

    companion object {
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            if (!SocketManager.hasSession(context)) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, ChatService::class.java))
            } catch (e: Exception) {
                // Android không cho khởi động dịch vụ lúc app đang ở nền: bỏ qua, lần mở app sau sẽ thử lại
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ChatService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ChatNotifier.createChannels(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, LoginActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, ChatNotifier.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_chat_bubble)
            .setContentTitle("HelloHAU đang chạy nền")
            .setContentText("Bạn sẽ nhận được thông báo khi có tin nhắn mới")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Kết nối (hoặc giữ kết nối cũ); Socket.IO tự kết nối lại khi có mạng trở lại
        SocketManager.connect(this)
        return START_STICKY
    }
}
