package Com.hau.name.webrtc

import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.ValueEventListener

/**
 * Trao đổi tín hiệu WebRTC (offer / answer / ICE candidates) qua Firebase Realtime Database,
 * phía ĐIỆN THOẠI, cho đúng 1 máy tính [viewerId].
 *
 * Cấu trúc Firebase:
 * rooms/{code}/viewers/{viewerId}/
 *   present        : true — máy tính ghi khi bắt đầu kết nối; Firebase tự xoá nếu máy tính mất kết nối
 *   hostGeneration : Long — điện thoại sinh giá trị MỚI mỗi lần (re)bắt đầu đàm phán
 *   gen/{generation}/
 *     offer              : { sdp, type } — điện thoại ghi
 *     answer             : { sdp, type } — máy tính ghi
 *     iceCandidatesHost  : điện thoại ghi
 *     iceCandidatesCtrl  : máy tính ghi
 */
class SignalingClient(
    roomCode: String,
    viewerId: String,
    private val listener: Listener
) {
    interface Listener {
        fun onAnswerReceived(sdp: String)
        fun onIceCandidateReceived(sdpMid: String, sdpMLineIndex: Int, candidate: String)
        /** "present" của máy tính vừa biến mất (máy tính tắt hoặc rớt Firebase). */
        fun onRemoteDisconnected()
        /** "present" của máy tính đang có mặt trở lại. */
        fun onRemotePresent()
    }

    private val viewerRef: DatabaseReference =
        RoomDb.instance().reference
            .child("rooms").child(roomCode).child("viewers").child(viewerId)

    /** Node Firebase của "thế hệ" đàm phán hiện tại — nơi thực sự đọc/ghi offer/answer/ICE. */
    private var genRef: DatabaseReference? = null

    private var answerListener: ValueEventListener? = null
    private var iceListener: ValueEventListener? = null
    private var presentListener: ValueEventListener? = null

    /** Bắt đầu lắng nghe — gọi ngay sau khi PeerConnection đã sẵn sàng. */
    fun start() {
        // Mở 1 "thế hệ" đàm phán mới cho riêng máy tính này, dọn dữ liệu cũ.
        val generation = System.currentTimeMillis()
        val gen = viewerRef.child("gen").child(generation.toString())
        genRef = gen
        viewerRef.child("gen").removeValue()
        viewerRef.child("hostGeneration").setValue(generation)

        answerListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val sdp = snapshot.child("sdp").getValue(String::class.java) ?: return
                listener.onAnswerReceived(sdp)
            }
            override fun onCancelled(error: DatabaseError) {}
        }
        gen.child("answer").addValueEventListener(answerListener!!)

        iceListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                snapshot.children.forEach { child ->
                    val sdpMid = child.child("sdpMid").getValue(String::class.java) ?: return@forEach
                    val sdpMLineIndex = child.child("sdpMLineIndex").getValue(Int::class.java) ?: return@forEach
                    val candidate = child.child("candidate").getValue(String::class.java) ?: return@forEach
                    listener.onIceCandidateReceived(sdpMid, sdpMLineIndex, candidate)
                }
            }
            override fun onCancelled(error: DatabaseError) {}
        }
        gen.child(ICE_FROM_PC).addValueEventListener(iceListener!!)

        // Theo dõi "present" của máy tính: biến mất = máy tính rời đi, xuất hiện lại = đã quay về.
        presentListener = object : ValueEventListener {
            var sawPresent = false
            override fun onDataChange(snapshot: DataSnapshot) {
                if (snapshot.exists()) {
                    sawPresent = true
                    listener.onRemotePresent()
                } else if (sawPresent) {
                    listener.onRemoteDisconnected()
                }
            }
            override fun onCancelled(error: DatabaseError) {}
        }
        viewerRef.child("present").addValueEventListener(presentListener!!)
    }

    fun sendOffer(sdp: String) {
        genRef?.child("offer")?.setValue(mapOf("type" to "offer", "sdp" to sdp))
    }

    fun sendIceCandidate(sdpMid: String, sdpMLineIndex: Int, candidate: String) {
        genRef?.child(ICE_FROM_PHONE)?.push()?.setValue(
            mapOf("sdpMid" to sdpMid, "sdpMLineIndex" to sdpMLineIndex, "candidate" to candidate)
        )
    }

    /** Dọn toàn bộ listener khi phiên kết thúc để tránh rò rỉ bộ nhớ. */
    fun release() {
        answerListener?.let { genRef?.child("answer")?.removeEventListener(it) }
        iceListener?.let { genRef?.child(ICE_FROM_PC)?.removeEventListener(it) }
        presentListener?.let { viewerRef.child("present").removeEventListener(it) }
    }

    private companion object {
        const val ICE_FROM_PHONE = "iceCandidatesHost"
        const val ICE_FROM_PC = "iceCandidatesCtrl"
    }
}
