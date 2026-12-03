package vn.edu.hau.hellohau

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

data class ConversationItem(
    val id: Long,
    val name: String,
    val lastMessage: String,
    val time: String,
    val isOnline: Boolean
)

class ConversationAdapter(
    private val conversations: List<ConversationItem>,
    private val onItemClick: (ConversationItem) -> Unit
) : RecyclerView.Adapter<ConversationAdapter.ViewHolder>() {

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val tvName: TextView = itemView.findViewById(R.id.tvName)
        val tvMessage: TextView = itemView.findViewById(R.id.tvMessage)
        val tvTime: TextView = itemView.findViewById(R.id.tvTime)
        val viewOnline: View = itemView.findViewById(R.id.viewOnline)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_message, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = conversations[position]
        holder.tvName.text = item.name
        holder.tvMessage.text = item.lastMessage
        holder.tvTime.text = item.time
        holder.viewOnline.visibility = if (item.isOnline) View.VISIBLE else View.GONE

        holder.itemView.setOnClickListener {
            onItemClick(item)
        }
    }

    override fun getItemCount(): Int = conversations.size
}
