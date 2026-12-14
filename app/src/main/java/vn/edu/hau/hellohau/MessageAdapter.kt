package vn.edu.hau.hellohau

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.socket.MediaLoader

class MessageAdapter(
    private val messages: MutableList<ChatMessage>,
    /** Lời mời vào nhóm còn chờ trả lời không (còn hạn và chưa xử lý). */
    private val isInvitePending: (Long) -> Boolean = { false },
    private val onInviteAnswer: (inviteId: Long, accept: Boolean) -> Unit = { _, _ -> }
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_SENT = 1
        private const val VIEW_TYPE_RECEIVED = 2
        private const val VIEW_TYPE_SYSTEM = 3

        /** Tin chữ hiện ô chữ, tin ảnh/GIF hiện ảnh thay cho ô chữ. */
        fun bindBody(message: ChatMessage, tvBody: TextView, ivImage: ImageView) {
            val ref = message.imageRef
            if (ref.isNullOrEmpty()) {
                ivImage.visibility = View.GONE
                ivImage.tag = null
                tvBody.visibility = View.VISIBLE
                tvBody.text = message.content
            } else {
                tvBody.visibility = View.GONE
                ivImage.visibility = View.VISIBLE
                MediaLoader.load(ivImage, ref)
            }
        }
    }

    override fun getItemViewType(position: Int): Int {
        val m = messages[position]
        return when {
            m.messageType == "system" -> VIEW_TYPE_SYSTEM
            m.isSentByMe -> VIEW_TYPE_SENT
            else -> VIEW_TYPE_RECEIVED
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        if (viewType == VIEW_TYPE_SYSTEM) {
            return SystemViewHolder(inflater.inflate(R.layout.item_message_system, parent, false))
        }
        return if (viewType == VIEW_TYPE_SENT) {
            val view = inflater.inflate(R.layout.item_message_sent, parent, false)
            SentMessageViewHolder(view)
        } else {
            val view = inflater.inflate(R.layout.item_message_received, parent, false)
            ReceivedMessageViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val message = messages[position]
        if (holder is SentMessageViewHolder) {
            holder.bind(message)
        } else if (holder is ReceivedMessageViewHolder) {
            holder.bind(message)
        } else if (holder is SystemViewHolder) {
            holder.text.text = message.content
        }
    }

    override fun getItemCount(): Int = messages.size

    fun addMessage(message: ChatMessage) {
        messages.add(message)
        notifyItemInserted(messages.size - 1)
    }

    class SentMessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvMessageBody: TextView = itemView.findViewById(R.id.tvMessageBody)
        private val ivImage: ImageView = itemView.findViewById(R.id.ivImage)
        private val tvTime: TextView = itemView.findViewById(R.id.tvTime)

        fun bind(message: ChatMessage) {
            bindBody(message, tvMessageBody, ivImage)
            tvTime.text = message.timestamp
        }
    }

    class SystemViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val text: TextView = itemView.findViewById(R.id.tvSystem)
    }

    inner class ReceivedMessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val layoutInvite: View = itemView.findViewById(R.id.layoutInvite)
        private val tvInviteState: TextView = itemView.findViewById(R.id.tvInviteState)
        private val tvSender: TextView = itemView.findViewById(R.id.tvSender)
        private val tvMessageBody: TextView = itemView.findViewById(R.id.tvMessageBody)
        private val ivImage: ImageView = itemView.findViewById(R.id.ivImage)
        private val tvTime: TextView = itemView.findViewById(R.id.tvTime)

        fun bind(message: ChatMessage) {
            tvSender.text = message.senderName
            bindBody(message, tvMessageBody, ivImage)
            tvTime.text = message.timestamp

            if (message.messageType == "group_invite") {
                val pending = isInvitePending(message.inviteId)
                layoutInvite.visibility = if (pending) View.VISIBLE else View.GONE
                tvInviteState.visibility = if (pending) View.GONE else View.VISIBLE
                tvInviteState.text = "Lời mời đã được xử lý hoặc đã hết hạn"
                itemView.findViewById<View>(R.id.btnInviteAccept).setOnClickListener {
                    onInviteAnswer(message.inviteId, true)
                }
                itemView.findViewById<View>(R.id.btnInviteDecline).setOnClickListener {
                    onInviteAnswer(message.inviteId, false)
                }
            } else {
                layoutInvite.visibility = View.GONE
                tvInviteState.visibility = View.GONE
            }
        }
    }
}
