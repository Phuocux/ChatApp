package vn.edu.hau.hellohau

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

data class FriendItem(
    val id: Long,
    val name: String,
    val status: String,
    val isOnline: Boolean,
    var friendshipStatus: String // "none", "sent_pending", "received_pending", "accepted"
)

class FriendsAdapter(
    private val friends: List<FriendItem>,
    private val onActionClick: (FriendItem) -> Unit
) : RecyclerView.Adapter<FriendsAdapter.ViewHolder>() {

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val tvFriendName: TextView = itemView.findViewById(R.id.tvFriendName)
        val tvFriendStatus: TextView = itemView.findViewById(R.id.tvFriendStatus)
        val viewFriendOnline: View = itemView.findViewById(R.id.viewFriendOnline)
        val btnFriendAction: Button = itemView.findViewById(R.id.btnFriendAction)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_friend, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = friends[position]
        holder.tvFriendName.text = item.name
        holder.tvFriendStatus.text = item.status
        holder.viewFriendOnline.visibility = if (item.isOnline) View.VISIBLE else View.GONE

        when (item.friendshipStatus) {
            "sent_pending" -> {
                holder.btnFriendAction.text = "Hủy kết bạn"
                holder.btnFriendAction.isEnabled = true
            }
            "received_pending" -> {
                holder.btnFriendAction.text = "Chấp nhận"
                holder.btnFriendAction.isEnabled = true
            }
            "accepted" -> {
                holder.btnFriendAction.text = "Bạn bè"
                holder.btnFriendAction.isEnabled = true
            }
            else -> {
                holder.btnFriendAction.text = "Kết bạn"
                holder.btnFriendAction.isEnabled = true
            }
        }

        holder.btnFriendAction.setOnClickListener {
            onActionClick(item)
        }
    }

    override fun getItemCount(): Int = friends.size
}
