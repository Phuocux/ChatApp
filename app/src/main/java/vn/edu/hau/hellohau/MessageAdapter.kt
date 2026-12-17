package vn.edu.hau.hellohau

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import vn.edu.hau.hellohau.media.FileOpener
import vn.edu.hau.hellohau.socket.AvatarLoader
import vn.edu.hau.hellohau.socket.MediaLoader
import vn.edu.hau.hellohau.socket.SocketManager

class MessageAdapter(
    private val messages: MutableList<ChatMessage>,
    /** Lời mời vào nhóm còn chờ trả lời không (còn hạn và chưa xử lý). */
    private val isInvitePending: (Long) -> Boolean = { false },
    private val onInviteAnswer: (inviteId: Long, accept: Boolean) -> Unit = { _, _ -> },
    /** Bấm vào ảnh / video / tệp. */
    private val onMediaClick: (ChatMessage) -> Unit = {},
    /** Nhấn giữ tin nhắn: hiện bảng Sao chép / Sửa / Thu hồi. */
    private val onMessageLongClick: (ChatMessage) -> Unit = {},
    /** Bấm vào tin gửi lỗi. */
    private val onFailedClick: (ChatMessage) -> Unit = {},
    /** Phòng chung / nhóm: hiện tên và ảnh người gửi. Nhắn riêng thì không cần. */
    private val showSenderNames: Boolean = true
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_SENT = 1
        private const val VIEW_TYPE_RECEIVED = 2
        private const val VIEW_TYPE_SYSTEM = 3
    }

    /** Các ô hiển thị nội dung tin (chữ / ảnh / video / tệp), dùng chung cho tin gửi và tin nhận. */
    private inner class Body(itemView: View, private val mine: Boolean) {
        val bubble: View = itemView.findViewById(R.id.layoutBubble)
        val text: TextView = itemView.findViewById(R.id.tvMessageBody)
        val image: ImageView = itemView.findViewById(R.id.ivImage)
        val video: View = itemView.findViewById(R.id.frameVideo)
        val videoThumb: ImageView = itemView.findViewById(R.id.ivVideoThumb)
        val videoSize: TextView = itemView.findViewById(R.id.tvVideoSize)
        val file: View = itemView.findViewById(R.id.layoutFile)
        val fileName: TextView = itemView.findViewById(R.id.tvFileName)
        val fileSize: TextView = itemView.findViewById(R.id.tvFileSize)
        val fileExt: TextView = itemView.findViewById(R.id.tvFileExt)

        fun bind(m: ChatMessage) {
            text.visibility = View.GONE
            image.visibility = View.GONE
            video.visibility = View.GONE
            file.visibility = View.GONE
            val context = text.context
            val ref = m.imageRef

            if (m.recalled) {
                text.visibility = View.VISIBLE
                text.text = "Tin nhắn đã được thu hồi"
                text.setTypeface(null, Typeface.ITALIC)
                text.setBackgroundResource(R.drawable.bg_message_recalled)
                text.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                return
            }
            text.setTypeface(null, Typeface.NORMAL)
            text.setBackgroundResource(if (mine) R.drawable.bg_message_sent else R.drawable.bg_message_received)
            text.setTextColor(ContextCompat.getColor(context, if (mine) R.color.white else R.color.text_primary))

            when {
                m.messageType == "image" && !ref.isNullOrEmpty() -> {
                    image.visibility = View.VISIBLE
                    MediaLoader.load(image, ref)
                }
                m.messageType == "video" && !ref.isNullOrEmpty() -> {
                    video.visibility = View.VISIBLE
                    MediaLoader.loadVideoThumb(videoThumb, ref)
                    val size = FileOpener.formatSize(m.fileSize)
                    videoSize.visibility = if (size.isEmpty()) View.GONE else View.VISIBLE
                    videoSize.text = size
                }
                m.messageType == "file" && !ref.isNullOrEmpty() -> {
                    file.visibility = View.VISIBLE
                    fileName.text = m.content
                    fileExt.text = m.content.substringAfterLast('.', "")
                    fileSize.text = listOf(FileOpener.formatSize(m.fileSize), "Bấm để mở")
                        .filter { it.isNotEmpty() }.joinToString(" · ")
                }
                else -> {
                    text.visibility = View.VISIBLE
                    text.text = m.content
                }
            }
        }

        fun setClicks(m: ChatMessage) {
            val open = View.OnClickListener { onMediaClick(m) }
            image.setOnClickListener(open)
            video.setOnClickListener(open)
            file.setOnClickListener(open)
            val longClick = View.OnLongClickListener {
                onMessageLongClick(m)
                true
            }
            for (v in listOf(text, image, video, file, bubble)) v.setOnLongClickListener(longClick)
            text.setOnClickListener(if (m.isFailed) View.OnClickListener { onFailedClick(m) } else null)
        }
    }

    override fun getItemViewType(position: Int): Int {
        val m = messages[position]
        return when {
            m.messageType == "system" || m.messageType == "date" -> VIEW_TYPE_SYSTEM
            m.isSentByMe -> VIEW_TYPE_SENT
            else -> VIEW_TYPE_RECEIVED
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_SYSTEM -> SystemViewHolder(inflater.inflate(R.layout.item_message_system, parent, false))
            VIEW_TYPE_SENT -> SentMessageViewHolder(inflater.inflate(R.layout.item_message_sent, parent, false))
            else -> ReceivedMessageViewHolder(inflater.inflate(R.layout.item_message_received, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val message = messages[position]
        when (holder) {
            is SentMessageViewHolder -> holder.bind(message)
            is ReceivedMessageViewHolder -> holder.bind(message)
            is SystemViewHolder -> holder.text.text = message.content
        }
    }

    override fun getItemCount(): Int = messages.size

    fun addMessage(message: ChatMessage) {
        messages.add(message)
        notifyItemInserted(messages.size - 1)
    }

    inner class SentMessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val body = Body(itemView, mine = true)
        private val tvTime: TextView = itemView.findViewById(R.id.tvTime)
        private val tvStatus: TextView = itemView.findViewById(R.id.tvStatus)

        fun bind(message: ChatMessage) {
            body.bind(message)
            body.setClicks(message)
            val context = itemView.context
            when {
                message.isFailed -> {
                    tvTime.text = "Gửi lỗi · Nhấn giữ để gửi lại"
                    tvTime.setTextColor(ContextCompat.getColor(context, R.color.status_error))
                }
                message.isPending -> {
                    tvTime.text = "Đang gửi..."
                    tvTime.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                }
                else -> {
                    tvTime.text = if (message.edited && !message.recalled) "${message.timestamp} · đã sửa" else message.timestamp
                    tvTime.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                }
            }
            if (message.statusText.isNotEmpty() && !message.isPending) {
                tvStatus.visibility = View.VISIBLE
                tvStatus.text = message.statusText
                val seen = message.statusText.startsWith("✓✓")
                tvStatus.setTextColor(ContextCompat.getColor(context, if (seen) R.color.status_seen else R.color.text_secondary))
            } else {
                tvStatus.visibility = View.GONE
            }
        }
    }

    class SystemViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val text: TextView = itemView.findViewById(R.id.tvSystem)
    }

    inner class ReceivedMessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val body = Body(itemView, mine = false)
        private val layoutInvite: View = itemView.findViewById(R.id.layoutInvite)
        private val tvInviteState: TextView = itemView.findViewById(R.id.tvInviteState)
        private val tvSender: TextView = itemView.findViewById(R.id.tvSender)
        private val imgAvatar: ImageView = itemView.findViewById(R.id.imgSenderAvatar)
        private val tvTime: TextView = itemView.findViewById(R.id.tvTime)

        fun bind(message: ChatMessage) {
            // Tên người gửi chỉ hiện ở tin đầu của một chuỗi tin liên tiếp (phòng chung / nhóm)
            tvSender.visibility = if (showSenderNames && message.showSender) View.VISIBLE else View.GONE
            tvSender.text = message.senderName
            if (message.showAvatar) {
                imgAvatar.visibility = View.VISIBLE
                AvatarLoader.load(imgAvatar, message.senderName, SocketManager.avatarVersionOf(message.senderName))
            } else {
                imgAvatar.visibility = View.INVISIBLE
            }
            body.bind(message)
            body.setClicks(message)
            tvTime.text = if (message.edited && !message.recalled) "${message.timestamp} · đã sửa" else message.timestamp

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
