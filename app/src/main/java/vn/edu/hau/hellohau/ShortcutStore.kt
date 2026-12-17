package vn.edu.hau.hellohau

import android.content.Context

/**
 * Lưu danh sách cuộc trò chuyện được ghim lên Shortcut (trên máy, riêng cho từng tài khoản).
 * Mỗi cuộc trò chuyện có một khoá: "pub" (phòng chung), "g:<id nhóm>" hoặc "u:<tên tài khoản>".
 */
object ShortcutStore {
    private const val PREFS = "shortcuts"

    fun keyOf(item: ConversationItem): String = when {
        item.groupId != 0L -> "g:${item.groupId}"
        item.id == vn.edu.hau.hellohau.socket.SocketManager.PUBLIC_ROOM_ID &&
            item.name == "Phòng hoạt động chung" -> "pub"
        else -> "u:${item.name}"
    }

    fun pinned(context: Context, owner: String): Set<String> =
        prefs(context).getStringSet(owner, emptySet())?.toSet() ?: emptySet()

    fun isPinned(context: Context, owner: String, item: ConversationItem): Boolean =
        keyOf(item) in pinned(context, owner)

    fun pin(context: Context, owner: String, item: ConversationItem) =
        save(context, owner, pinned(context, owner) + keyOf(item))

    fun unpin(context: Context, owner: String, item: ConversationItem) =
        save(context, owner, pinned(context, owner) - keyOf(item))

    /** Thay toàn bộ danh sách ghim (dùng cho bảng chọn nhiều). */
    fun setPinned(context: Context, owner: String, keys: Set<String>) = save(context, owner, keys)

    private fun save(context: Context, owner: String, keys: Set<String>) =
        prefs(context).edit().putStringSet(owner, HashSet(keys)).apply()

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
