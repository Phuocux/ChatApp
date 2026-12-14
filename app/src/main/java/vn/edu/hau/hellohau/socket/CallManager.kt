package vn.edu.hau.hellohau.socket

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.json.JSONObject
import vn.edu.hau.hellohau.CallActivity
import vn.edu.hau.hellohau.IncomingCallActivity

/**
 * Quản lý cuộc gọi thoại / video qua server LAN.
 *
 * App không chạy ngầm, nên cuộc gọi đến chỉ hiện khi app đang mở:
 * - đang ở bất kỳ màn hình nào của app -> hiện ngay màn hình cuộc gọi đến (Nghe / Từ chối);
 * - mở app trong lúc người kia vẫn đang gọi -> server báo lại, màn hình cuộc gọi đến hiện lên.
 */
object CallManager {

    val SERVER_EVENTS = listOf(
        "incoming_call", "call_ringing", "call_accepted", "call_signal", "call_ended", "call_taken"
    )

    data class IncomingCall(val callId: String, val from: String, val video: Boolean)

    /** Màn hình đang theo dõi một cuộc gọi (CallActivity hoặc IncomingCallActivity). */
    interface Listener {
        fun onRinging(online: Boolean) {}
        fun onAccepted() {}
        fun onSignal(data: JSONObject) {}
        fun onEnded(reason: String)
    }

    /** Cuộc gọi đến đang đổ chuông (chưa nghe / từ chối). */
    var incoming: IncomingCall? = null
        private set

    private var activeCallId: String? = null
    private var listener: Listener? = null
    private var resumedActivity: Activity? = null
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        // Theo dõi màn hình đang mở để hiện cuộc gọi đến lên trên
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) {
                    resumedActivity = activity
                    showIncomingIfNeeded()
                }

                override fun onActivityPaused(activity: Activity) {
                    if (resumedActivity === activity) resumedActivity = null
                }

                override fun onActivityCreated(a: Activity, b: Bundle?) {}
                override fun onActivityStarted(a: Activity) {}
                override fun onActivityStopped(a: Activity) {}
                override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
                override fun onActivityDestroyed(a: Activity) {}
            })
    }

    fun setListener(callId: String, l: Listener?) {
        activeCallId = callId
        listener = l
    }

    fun clearListener(l: Listener) {
        if (listener === l) {
            listener = null
            activeCallId = null
        }
    }

    // ================= GỬI LÊN SERVER =================

    fun invite(callId: String, target: String, video: Boolean): Boolean =
        SocketManager.emit("call_invite", JSONObject().put("callId", callId).put("target", target).put("video", video))

    /** Người dùng đã bấm Nghe: thôi hiện màn hình cuộc gọi đến. */
    fun takeIncoming(callId: String) {
        if (incoming?.callId == callId) incoming = null
    }

    fun accept(callId: String): Boolean {
        takeIncoming(callId)
        return SocketManager.emit("call_accept", JSONObject().put("callId", callId))
    }

    fun reject(callId: String) {
        if (incoming?.callId == callId) incoming = null
        SocketManager.emit("call_reject", JSONObject().put("callId", callId))
    }

    fun end(callId: String) {
        SocketManager.emit("call_end", JSONObject().put("callId", callId))
    }

    fun signal(callId: String, data: JSONObject) {
        SocketManager.emit("call_signal", JSONObject().put("callId", callId).put("data", data))
    }

    // ================= NHẬN TỪ SERVER (main thread) =================

    fun onServerEvent(event: String, data: JSONObject) {
        val callId = data.optString("callId")
        when (event) {
            "incoming_call" -> {
                // Đang trong cuộc gọi khác thì server đã báo bận, không tới đây
                incoming = IncomingCall(callId, data.optString("from"), data.optBoolean("video"))
                showIncomingIfNeeded()
            }
            "call_ended", "call_taken" -> {
                val reason = if (event == "call_taken") "taken" else data.optString("reason")
                if (incoming?.callId == callId) incoming = null
                if (activeCallId == callId) listener?.onEnded(reason)
            }
            "call_ringing" -> if (activeCallId == callId) listener?.onRinging(data.optBoolean("online"))
            "call_accepted" -> if (activeCallId == callId) listener?.onAccepted()
            "call_signal" -> if (activeCallId == callId) {
                data.optJSONObject("data")?.let { listener?.onSignal(it) }
            }
        }
    }

    /** Mất kết nối server: cuộc gọi đang đổ chuông coi như kết thúc (server cũng tự huỷ). */
    fun onDisconnected() {
        incoming = null
        if (activeCallId != null) listener?.onEnded("disconnected")
    }

    private fun showIncomingIfNeeded() {
        val call = incoming ?: return
        val activity = resumedActivity ?: return
        if (activity is IncomingCallActivity || activity is CallActivity) return
        activity.startActivity(Intent(activity, IncomingCallActivity::class.java).apply {
            putExtra(IncomingCallActivity.EXTRA_CALL_ID, call.callId)
            putExtra(IncomingCallActivity.EXTRA_FROM, call.from)
            putExtra(IncomingCallActivity.EXTRA_VIDEO, call.video)
        })
    }

    /** Lời nhắn hiện cho người dùng khi cuộc gọi kết thúc. */
    fun endMessage(reason: String): String = when (reason) {
        "rejected" -> "Người kia đã từ chối cuộc gọi"
        "no_answer" -> "Không có người nghe máy"
        "busy" -> "Người kia đang trong cuộc gọi khác"
        "disconnected" -> "Mất kết nối, cuộc gọi đã kết thúc"
        "invalid" -> "Không gọi được cho người này"
        "taken" -> "Đã nghe máy trên thiết bị khác"
        else -> "Cuộc gọi đã kết thúc"
    }
}
