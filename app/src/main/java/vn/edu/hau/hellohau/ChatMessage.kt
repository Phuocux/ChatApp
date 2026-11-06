package vn.edu.hau.hellohau

data class ChatMessage(
    val id: Long = 0,
    val senderName: String,
    val content: String,
    val timestamp: String,
    val isSentByMe: Boolean
)
