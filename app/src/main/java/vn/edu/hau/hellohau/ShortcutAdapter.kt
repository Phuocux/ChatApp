package vn.edu.hau.hellohau

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.socket.AvatarLoader

/**
 * Danh sách ngang Shortcut: ô đầu tiên luôn là nút "+", sau đó là các cuộc trò chuyện đã ghim
 * (đã được xếp theo tin mới nhất trước khi truyền vào).
 */
class ShortcutAdapter(
    private val pinned: List<ConversationItem>,
    private val onAddClick: () -> Unit,
    private val onItemClick: (ConversationItem) -> Unit,
    private val onItemLongClick: (ConversationItem) -> Unit
) : RecyclerView.Adapter<ShortcutAdapter.ViewHolder>() {

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val imgAvatar: ImageView = itemView.findViewById(R.id.imgShortcutAvatar)
        val imgAdd: ImageView = itemView.findViewById(R.id.imgShortcutAdd)
        val viewOnline: View = itemView.findViewById(R.id.viewShortcutOnline)
        val tvUnread: TextView = itemView.findViewById(R.id.tvShortcutUnread)
        val tvName: TextView = itemView.findViewById(R.id.tvShortcutName)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_shortcut, parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        if (position == 0) {
            holder.imgAdd.visibility = View.VISIBLE
            holder.imgAvatar.visibility = View.INVISIBLE
            holder.viewOnline.visibility = View.GONE
            holder.tvUnread.visibility = View.GONE
            holder.tvName.text = "Ghim"
            holder.itemView.setOnClickListener { onAddClick() }
            holder.itemView.setOnLongClickListener(null)
            return
        }

        val item = pinned[position - 1]
        holder.imgAdd.visibility = View.GONE
        holder.imgAvatar.visibility = View.VISIBLE
        if (item.groupId != 0L || ShortcutStore.keyOf(item) == "pub") {
            holder.imgAvatar.tag = null
            holder.imgAvatar.setImageResource(R.drawable.ic_group)
        } else {
            AvatarLoader.load(holder.imgAvatar, item.name, item.avatarVersion)
        }
        holder.tvName.text = item.name
        holder.viewOnline.visibility =
            if (item.isOnline && item.groupId == 0L && ShortcutStore.keyOf(item) != "pub") View.VISIBLE else View.GONE
        holder.tvUnread.visibility = if (item.unreadCount > 0) View.VISIBLE else View.GONE
        holder.tvUnread.text = if (item.unreadCount > 99) "99+" else item.unreadCount.toString()
        holder.itemView.setOnClickListener { onItemClick(item) }
        holder.itemView.setOnLongClickListener { onItemLongClick(item); true }
    }

    override fun getItemCount(): Int = pinned.size + 1
}
