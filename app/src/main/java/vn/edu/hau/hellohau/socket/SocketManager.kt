package vn.edu.hau.hellohau.socket

import android.util.Log
import io.socket.client.IO
import io.socket.client.Socket
import org.json.JSONObject
import java.net.URISyntaxException

object SocketManager {

    private const val TAG = "SocketManager"

    // Địa chỉ server Socket.IO (10.0.2.2 là localhost từ Emulator Android)
    private const val SERVER_URL = "http://10.0.2.2:3000"

    private var socket: Socket? = null

    fun connect() {
        if (socket != null && socket!!.connected()) return

        try {
            val opts = IO.Options().apply {
                forceNew = true
                reconnection = true
            }
            socket = IO.socket(SERVER_URL, opts)

            socket?.on(Socket.EVENT_CONNECT) {
                Log.d(TAG, "Socket connected: ${socket?.id()}")
            }

            socket?.on(Socket.EVENT_DISCONNECT) {
                Log.d(TAG, "Socket disconnected")
            }

            socket?.on(Socket.EVENT_CONNECT_ERROR) { args ->
                Log.e(TAG, "Socket connection error: ${args.getOrNull(0)}")
            }

            socket?.connect()
        } catch (e: URISyntaxException) {
            Log.e(TAG, "Socket URL syntax error: ${e.message}")
        }
    }

    fun disconnect() {
        socket?.disconnect()
        socket?.off()
        socket = null
    }

    fun isConnected(): Boolean {
        return socket?.connected() == true
    }

    // Gửi sự kiện vào phòng chat
    fun joinRoom(roomId: String, username: String) {
        val data = JSONObject().apply {
            put("roomId", roomId)
            put("username", username)
        }
        socket?.emit("join_room", data)
    }

    // Gửi tin nhắn qua Socket
    fun sendMessage(roomId: String, senderId: Long, senderName: String, message: String) {
        val data = JSONObject().apply {
            put("roomId", roomId)
            put("senderId", senderId)
            put("senderName", senderName)
            put("message", message)
            put("timestamp", System.currentTimeMillis())
        }
        socket?.emit("send_message", data)
    }

    // Lắng nghe tin nhắn mới từ Server
    fun onNewMessage(listener: (senderId: Long, senderName: String, message: String) -> Unit) {
        socket?.on("receive_message") { args ->
            if (args.isNotEmpty() && args[0] is JSONObject) {
                val data = args[0] as JSONObject
                val senderId = data.optLong("senderId", -1L)
                val senderName = data.optString("senderName", "")
                val message = data.optString("message", "")

                listener(senderId, senderName, message)
            }
        }
    }

    fun removeMessageListener() {
        socket?.off("receive_message")
    }
}
