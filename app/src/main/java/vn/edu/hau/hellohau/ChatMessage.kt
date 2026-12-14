package vn.edu.hau.hellohau

data class ChatMessage(
    val id: Long = 0,
    val senderName: String,
    val content: String,
    val timestamp: String,
    val isSentByMe: Boolean,
    val imageRef: String? = null, // ảnh/GIF: đường dẫn trên máy hoặc tên file trên server
    val messageType: String = "text", // text | image | system | group_invite
    val inviteId: Long = 0L // với group_invite: id lời mời trên server
)
