package vn.edu.hau.hellohau

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import vn.edu.hau.hellohau.socket.AvatarLoader

/**
 * Bottom sheet chọn cuộc trò chuyện để ghim lên Shortcut.
 * Hiện mọi cuộc trò chuyện (đã ghim được chọn sẵn và đứng đầu), có tìm kiếm theo tên,
 * chọn / bỏ chọn nhiều cuộc rồi bấm "Xong" để lưu một lần.
 */
class PinPickerSheet(
    private val activity: Activity,
    private val owner: String,
    conversations: List<ConversationItem>,
    private val onSaved: () -> Unit
) {
    private val initialKeys = ShortcutStore.pinned(activity, owner)
    /** Cuộc đã ghim lên đầu (giữ thứ tự cũ trong từng phần). */
    private val all: List<ConversationItem> =
        conversations.filter { ShortcutStore.keyOf(it) in initialKeys } +
            conversations.filter { ShortcutStore.keyOf(it) !in initialKeys }
    private val selected = LinkedHashSet(all.map { ShortcutStore.keyOf(it) }.filter { it in initialKeys })
    private var shown: List<ConversationItem> = all

    private val sheet = BottomSheetDialog(activity, R.style.RoundedBottomSheet)
    private val view = LayoutInflater.from(activity).inflate(R.layout.bottom_sheet_pin_picker, null)
    private val tvCount: TextView = view.findViewById(R.id.tvPinCount)
    private val tvEmpty: TextView = view.findViewById(R.id.tvPinEmpty)
    private val btnDone: MaterialButton = view.findViewById(R.id.btnPinDone)
    private val adapter = Adapter()

    fun show() {
        // Danh sách cao khoảng một nửa màn hình
        view.findViewById<View>(R.id.layoutPinList).layoutParams.height =
            (activity.resources.displayMetrics.heightPixels * 0.5f).toInt()

        view.findViewById<RecyclerView>(R.id.rvPinPicker).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = this@PinPickerSheet.adapter
        }
        view.findViewById<EditText>(R.id.etPinSearch).doAfterTextChanged { text ->
            val q = text?.toString()?.trim().orEmpty()
            shown = if (q.isEmpty()) all else all.filter { it.name.contains(q, ignoreCase = true) }
            adapter.notifyDataSetChanged()
            tvEmpty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        }
        view.findViewById<ImageButton>(R.id.btnPinClose).setOnClickListener { sheet.dismiss() }
        btnDone.setOnClickListener {
            // Giữ lại khoá ghim của cuộc không còn trong danh sách (vd. chưa tải xong)
            val visibleKeys = all.map { ShortcutStore.keyOf(it) }.toSet()
            ShortcutStore.setPinned(activity, owner, initialKeys.filter { it !in visibleKeys }.toSet() + selected)
            sheet.dismiss()
            onSaved()
        }
        updateHeader()

        sheet.setContentView(view)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        sheet.show()
    }

    private fun updateHeader() {
        tvCount.text = if (selected.isEmpty()) "Chọn cuộc trò chuyện để truy cập nhanh"
        else "Đã chọn ${selected.size} cuộc trò chuyện"
        val changed = selected != initialKeys.intersect(all.map { ShortcutStore.keyOf(it) }.toSet())
        btnDone.text = if (changed) "Lưu (${selected.size})" else "Xong"
    }

    private fun isGroupLike(item: ConversationItem) =
        item.groupId != 0L || ShortcutStore.keyOf(item) == "pub"

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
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
            val item = shown[position]
            val key = ShortcutStore.keyOf(item)
            h.name.text = item.name

            if (isGroupLike(item)) {
                h.avatar.tag = null
                h.avatar.setImageResource(R.drawable.ic_group)
                h.online.visibility = View.GONE
            } else {
                AvatarLoader.load(h.avatar, item.name, item.avatarVersion)
                h.online.visibility = if (item.isOnline) View.VISIBLE else View.GONE
            }

            val kind = when {
                key == "pub" -> "Phòng chung"
                item.groupId != 0L -> "Nhóm"
                item.isOnline -> "Đang hoạt động"
                else -> ""
            }
            val preview = if (item.senderName.isEmpty()) item.lastMessage
            else "${item.senderName}: ${item.lastMessage}"
            h.status.text = listOf(kind, preview).filter { it.isNotBlank() }.joinToString(" · ")
            h.status.visibility = if (h.status.text.isNullOrBlank()) View.GONE else View.VISIBLE
            h.status.maxLines = 1
            h.status.ellipsize = android.text.TextUtils.TruncateAt.END

            val isSelected = key in selected
            h.check.setBackgroundResource(if (isSelected) R.drawable.bg_check_on else R.drawable.bg_check_off)
            if (isSelected) h.check.setImageResource(R.drawable.ic_check) else h.check.setImageDrawable(null)
            h.itemView.setOnClickListener {
                if (!selected.remove(key)) selected.add(key)
                val pos = h.adapterPosition
                if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos)
                updateHeader()
            }
        }
    }
}
