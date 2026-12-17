package vn.edu.hau.hellohau

import android.graphics.Color
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.socket.AvatarLoader

data class ConversationItem(
    val id: Long,
    val name: String,
    val senderName: String,
    val lastMessage: String,
    val time: String,
    val isOnline: Boolean,
    val isUnread: Boolean = false,
    val avatarVersion: Long = 0L, // 0 = ảnh mặc định
    val groupId: Long = 0L, // khác 0: đây là nhóm chat
    val unreadCount: Int = 0,
    val sortTime: String = "" // thời gian tin cuối (để xếp cuộc trò chuyện mới lên đầu)
)

class ConversationAdapter(
    private val conversations: List<ConversationItem>,
    private val onItemClick: (ConversationItem) -> Unit,
    private val onItemLongClick: ((ConversationItem) -> Unit)? = null
) : RecyclerView.Adapter<ConversationAdapter.ViewHolder>() {

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val tvName: TextView = itemView.findViewById(R.id.tvName)
        val tvMessage: TextView = itemView.findViewById(R.id.tvMessage)
        val tvTime: TextView = itemView.findViewById(R.id.tvTime)
        val viewOnline: View = itemView.findViewById(R.id.viewOnline)
        val imgAvatar: ImageView = itemView.findViewById(R.id.imgAvatar)
        val tvUnread: TextView = itemView.findViewById(R.id.tvUnread)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_message, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = conversations[position]
        holder.tvName.text = item.name
        if (item.groupId != 0L) {
            holder.imgAvatar.tag = null
            holder.imgAvatar.setImageResource(R.drawable.ic_group)
        } else {
            AvatarLoader.load(holder.imgAvatar, item.name, item.avatarVersion)
        }

        // Hiển thị tên người gửi trước nội dung tin nhắn: "Tên: Nội dung" (tin hệ thống thì không có tên)
        val messageWithSender = if (item.senderName.isEmpty()) item.lastMessage else "${item.senderName}: ${item.lastMessage}"
        holder.tvMessage.text = messageWithSender

        // Nếu tin nhắn chưa đọc -> In đậm nội dung và đổi chữ màu đen
        holder.tvUnread.visibility = if (item.unreadCount > 0) View.VISIBLE else View.GONE
        holder.tvUnread.text = if (item.unreadCount > 99) "99+" else item.unreadCount.toString()

        if (item.isUnread || item.unreadCount > 0) {
            holder.tvMessage.setTypeface(null, Typeface.BOLD)
            holder.tvMessage.setTextColor(Color.BLACK)
            holder.tvTime.setTextColor(ContextCompat.getColor(holder.itemView.context, R.color.brand_primary))
        } else {
            holder.tvMessage.setTypeface(null, Typeface.NORMAL)
            val secondaryColor = ContextCompat.getColor(holder.itemView.context, R.color.text_secondary)
            holder.tvMessage.setTextColor(secondaryColor)
            holder.tvTime.setTextColor(secondaryColor)
        }

        holder.tvTime.text = item.time
        holder.viewOnline.visibility = if (item.isOnline) View.VISIBLE else View.GONE

        holder.itemView.setOnClickListener {
            onItemClick(item)
        }
        holder.itemView.setOnLongClickListener {
            onItemLongClick?.invoke(item)
            onItemLongClick != null
        }
    }

    override fun getItemCount(): Int = conversations.size
}
