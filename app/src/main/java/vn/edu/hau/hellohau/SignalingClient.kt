package vn.edu.hau.hellohau

import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import org.webrtc.IceCandidate
import java.util.UUID

/**
 * Trao đổi thông tin kết nối giữa 2 máy qua Firestore.
 *
 * rooms/{roomId}                  -> sessionId của cuộc gọi đang diễn ra
 * sessions/{sessionId}            -> offer, answer, ended
 * sessions/{sessionId}/caller     -> ICE candidate của người gọi
 * sessions/{sessionId}/callee     -> ICE candidate của người nghe
 */
class SignalingClient(
    private val roomId: String,
    private val isCaller: Boolean,
    private val onError: (String) -> Unit
) {
    private val db: FirebaseFirestore? by lazy {
        try {
            FirebaseFirestore.getInstance()
        } catch (e: Exception) {
            onError("Lỗi khởi tạo Firebase: ${e.message}")
            null
        }
    }

    private val room
        get() = db?.collection("rooms")?.document(roomId)

    private val listeners = mutableListOf<ListenerRegistration>()
    // Người gọi tạo mã ngay từ đầu để không bỏ sót ICE candidate
    private var sessionId: String? = if (isCaller) UUID.randomUUID().toString() else null

    private val session
        get() = db?.collection("sessions")?.document(sessionId!!)

    // ---------- Người gọi ----------

    fun sendOffer(sdp: String, onAnswer: (String) -> Unit, onEnded: () -> Unit) {
        val currentSession = session ?: return
        currentSession.set(mapOf("offer" to sdp, "ended" to false))
            .addOnFailureListener { onError("Không gửi được offer: ${it.message}") }
        room?.set(mapOf("sessionId" to sessionId))
            ?.addOnFailureListener { onError("Không tạo được phòng: ${it.message}") }

        var answered = false
        listeners += currentSession.addSnapshotListener { snap, error ->
            if (error != null) {
                onError("Lỗi Firestore: ${error.message}")
                return@addSnapshotListener
            }
            if (snap?.getBoolean("ended") == true) {
                onEnded()
                return@addSnapshotListener
            }
            val answer = snap?.getString("answer")
            if (answer != null && !answered) {
                answered = true
                onAnswer(answer)
            }
        }
    }

    // ---------- Người nghe ----------

    fun waitForOffer(onOffer: (String) -> Unit, onEnded: () -> Unit) {
        val currentRoom = room ?: return
        listeners += currentRoom.addSnapshotListener { snap, error ->
            if (error != null) {
                onError("Lỗi Firestore: ${error.message}")
                return@addSnapshotListener
            }
            val id = snap?.getString("sessionId") ?: return@addSnapshotListener
            if (sessionId != null) return@addSnapshotListener
            sessionId = id

            var received = false
            val currentSession = session ?: return@addSnapshotListener
            listeners += currentSession.addSnapshotListener { s, e ->
                if (e != null) {
                    onError("Lỗi Firestore: ${e.message}")
                    return@addSnapshotListener
                }
                if (s?.getBoolean("ended") == true) {
                    onEnded()
                    return@addSnapshotListener
                }
                val offer = s?.getString("offer")
                if (offer != null && !received) {
                    received = true
                    onOffer(offer)
                }
            }
        }
    }

    fun sendAnswer(sdp: String) {
        session?.update("answer", sdp)
            ?.addOnFailureListener { onError("Không gửi được answer: ${it.message}") }
    }

    // ---------- ICE candidate ----------

    fun sendCandidate(c: IceCandidate) {
        if (sessionId == null) return
        val mine = if (isCaller) "caller" else "callee"
        session?.collection(mine)?.add(
            mapOf(
                "sdpMid" to c.sdpMid,
                "sdpMLineIndex" to c.sdpMLineIndex,
                "sdp" to c.sdp
            )
        )
    }

    fun listenCandidates(onCandidate: (IceCandidate) -> Unit) {
        val other = if (isCaller) "callee" else "caller"
        val currentSession = session ?: return
        listeners += currentSession.collection(other).addSnapshotListener { snap, _ ->
            snap?.documentChanges
                ?.filter { it.type == DocumentChange.Type.ADDED }
                ?.forEach {
                    val d = it.document
                    onCandidate(
                        IceCandidate(
                            d.getString("sdpMid"),
                            d.getLong("sdpMLineIndex")!!.toInt(),
                            d.getString("sdp")
                        )
                    )
                }
        }
    }

    // ---------- Kết thúc ----------

    fun stopListening() {
        listeners.forEach { it.remove() }
        listeners.clear()
    }

    /** Báo cho máy bên kia biết cuộc gọi đã kết thúc. */
    fun endCall() {
        if (sessionId == null) return
        session?.update("ended", true)
        room?.delete()
    }
}
