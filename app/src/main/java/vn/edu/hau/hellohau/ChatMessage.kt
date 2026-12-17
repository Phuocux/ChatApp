package vn.edu.hau.hellohau

data class ChatMessage(
    val id: Long = 0,
    val senderName: String,
    val content: String,
    val timestamp: String,
    val isSentByMe: Boolean,
    val imageRef: String? = null, // ảnh / video / tệp: đường dẫn trên máy hoặc tên file trên server
    val messageType: String = "text", // text | image | video | file | system | group_invite | date
    val inviteId: Long = 0L, // với group_invite: id lời mời trên server
    val serverId: Long = 0L, // 0 = chưa lên server (đang chờ gửi)
    val clientId: String? = null,
    val isPending: Boolean = false,
    val isFailed: Boolean = false,
    val edited: Boolean = false,
    val recalled: Boolean = false,
    val fileSize: Long = 0L,
    val dateKey: String = "", // "yyyy-MM-dd" theo giờ máy, để chia nhóm theo ngày
    var statusText: String = "", // "Đã gửi", "Đã xem"... chỉ hiện dưới tin cuối của mình
    var showSender: Boolean = true, // tin đầu của chuỗi tin liền nhau cùng một người: hiện tên
    var showAvatar: Boolean = true  // tin cuối của chuỗi: hiện ảnh đại diện
)
