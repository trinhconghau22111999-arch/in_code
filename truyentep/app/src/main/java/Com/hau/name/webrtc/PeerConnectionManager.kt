package Com.hau.name.webrtc

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

private const val TAG = "PeerConnectionManager"

private const val DATA_CHANNEL_LABEL = "text"

// Tạm dừng gửi khi bộ đệm của DataChannel vượt mức này (vd. dán văn bản rất dài).
private const val BUFFERED_AMOUNT_HIGH_WATERMARK = 1L * 1024 * 1024

// Heartbeat qua DataChannel: trạng thái WebRTC có thể KHÔNG chuyển sang disconnected/failed dù
// đường truyền đã "treo", nên gửi 1 gói nhỏ định kỳ để máy tính biết dữ liệu thật sự còn chạy.
private const val HEARTBEAT_INTERVAL_MS = 5000L
// Chờ tối đa bấy nhiêu ms để ICE tự hồi phục từ DISCONNECTED trước khi dựng lại kết nối.
private const val DISCONNECT_GRACE_MS = 8000L

/**
 * Bọc WebRTC PeerConnection phía ĐIỆN THOẠI: chỉ có 1 DataChannel gửi chữ sang máy tính
 * (không có video/âm thanh), chế độ chỉ cùng mạng (xem [LanOnly]) nên không cần STUN/TURN.
 */
class PeerConnectionManager(
    val factory: PeerConnectionFactory,
    private val signalingClient: SignalingClient,
    private val onConnected: () -> Unit = {},
    private val onDisconnected: () -> Unit = {},
    /** Gọi khi DataChannel đổi trạng thái (mở/đóng). Có thể chạy trên luồng của WebRTC. */
    private val onChannelStateChanged: () -> Unit = {}
) {
    @Volatile private var released = false
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null

    private val heartbeatHandler = Handler(Looper.getMainLooper())
    private var heartbeatRunnable: Runnable? = null

    private val disconnectGraceHandler = Handler(Looper.getMainLooper())
    private var disconnectGraceRunnable: Runnable? = null

    private fun startDisconnectGrace() {
        if (disconnectGraceRunnable != null) return
        val r = Runnable {
            disconnectGraceRunnable = null
            if (peerConnection?.connectionState() != PeerConnection.PeerConnectionState.CONNECTED) {
                onDisconnected()
            }
        }
        disconnectGraceRunnable = r
        disconnectGraceHandler.postDelayed(r, DISCONNECT_GRACE_MS)
    }

    private fun cancelDisconnectGrace() {
        disconnectGraceRunnable?.let { disconnectGraceHandler.removeCallbacks(it) }
        disconnectGraceRunnable = null
    }

    private fun startHeartbeat() {
        stopHeartbeat()
        val runnable = object : Runnable {
            override fun run() {
                val channel = dataChannel
                if (channel != null && channel.state() == DataChannel.State.OPEN) {
                    try {
                        val ping = org.json.JSONObject().apply { put("type", "ping") }
                        channel.send(DataChannel.Buffer(
                            java.nio.ByteBuffer.wrap(ping.toString().toByteArray()), false
                        ))
                    } catch (e: Exception) { /* kênh vừa đóng giữa chừng - bỏ qua */ }
                    heartbeatHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
                }
            }
        }
        heartbeatRunnable = runnable
        heartbeatHandler.postDelayed(runnable, HEARTBEAT_INTERVAL_MS)
    }

    private fun stopHeartbeat() {
        heartbeatRunnable?.let { heartbeatHandler.removeCallbacks(it) }
        heartbeatRunnable = null
    }

    companion object {
        /** Tạo 1 PeerConnectionFactory dùng chung; nơi gọi tự dispose khi không cần nữa. */
        fun createFactory(context: Context): PeerConnectionFactory {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
            return PeerConnectionFactory.builder().createPeerConnectionFactory()
        }
    }

    /** Khởi tạo PeerConnection + DataChannel và bắt đầu lắng nghe signaling. */
    fun init() {
        // Không STUN/TURN: chỉ dùng địa chỉ mạng nội bộ.
        val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        peerConnection = factory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                if (!LanOnly.isLanCandidate(candidate.sdp)) return
                signalingClient.sendIceCandidate(
                    candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp
                )
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                Log.d(TAG, "PeerConnection state: $newState")
                when (newState) {
                    PeerConnection.PeerConnectionState.CONNECTED -> {
                        cancelDisconnectGrace() // có thể là tự hồi phục từ DISCONNECTED
                        onConnected()
                    }
                    // DISCONNECTED là trạng thái TẠM THỜI và thường tự hồi phục: chờ thêm một
                    // khoảng, quá hạn vẫn chưa hồi phục mới tính là mất kết nối thật.
                    PeerConnection.PeerConnectionState.DISCONNECTED -> startDisconnectGrace()
                    PeerConnection.PeerConnectionState.FAILED -> {
                        cancelDisconnectGrace()
                        onDisconnected()
                    }
                    else -> {}
                }
            }

            // Các callback bắt buộc nhưng không dùng
            override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(s: MediaStream?) {}
            override fun onRemoveStream(s: MediaStream?) {}
            override fun onDataChannel(d: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(r: RtpReceiver?, s: Array<out MediaStream>?) {}
        }) ?: throw IllegalStateException("Không tạo được PeerConnection")

        // Điện thoại luôn là bên tạo kênh. Tạo TRƯỚC createOffer() để kênh nằm ngay trong SDP đầu tiên.
        dataChannel = peerConnection?.createDataChannel(DATA_CHANNEL_LABEL, DataChannel.Init().apply { ordered = true })
        dataChannel?.registerObserver(object : DataChannel.Observer {
            override fun onStateChange() {
                Log.d(TAG, "DataChannel state: ${dataChannel?.state()}")
                when (dataChannel?.state()) {
                    DataChannel.State.OPEN -> startHeartbeat()
                    DataChannel.State.CLOSING, DataChannel.State.CLOSED -> stopHeartbeat()
                    else -> {}
                }
                onChannelStateChanged()
            }
            override fun onMessage(buffer: DataChannel.Buffer) { /* máy tính không gửi gì về */ }
            override fun onBufferedAmountChange(previousAmount: Long) {}
        })

        signalingClient.start()
    }

    /** Tạo và gửi offer (chỉ có DataChannel). */
    fun startOffer() {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
        }
        peerConnection?.createOffer(object : SdpObserver {
            override fun onCreateSuccess(offer: SessionDescription) {
                peerConnection?.setLocalDescription(simpleSdpObserver("setLocalDesc(offer)"), offer)
                signalingClient.sendOffer(offer.description)
            }
            override fun onCreateFailure(err: String?) { Log.e(TAG, "createOffer fail: $err") }
            override fun onSetSuccess() {}
            override fun onSetFailure(err: String?) {}
        }, constraints)
    }

    /** Nhận answer từ máy tính, set remote description. */
    fun handleAnswer(sdp: String) {
        val sessionDescription = SessionDescription(SessionDescription.Type.ANSWER, sdp)
        peerConnection?.setRemoteDescription(simpleSdpObserver("setRemoteDesc(answer)"), sessionDescription)
    }

    fun addIceCandidate(sdpMid: String, sdpMLineIndex: Int, candidate: String) {
        if (!LanOnly.isLanCandidate(candidate)) return
        peerConnection?.addIceCandidate(IceCandidate(sdpMid, sdpMLineIndex, candidate))
    }

    /** Gửi 1 tin JSON (chuỗi) qua DataChannel. Chờ nhẹ nếu bộ đệm gửi đang đầy. true = đã gửi. */
    fun sendJsonMessage(json: String): Boolean {
        val channel = dataChannel ?: return false
        if (!isReadyToSend()) return false
        return try {
            var waited = 0
            while (channel.bufferedAmount() > BUFFERED_AMOUNT_HIGH_WATERMARK && waited < 150) {
                Thread.sleep(20L); waited++
            }
            channel.send(DataChannel.Buffer(
                java.nio.ByteBuffer.wrap(json.toByteArray(Charsets.UTF_8)), false
            ))
        } catch (e: Exception) { false }
    }

    /** true nếu cả PeerConnection và DataChannel đều sẵn sàng để gửi. */
    fun isReadyToSend(): Boolean {
        if (released) return false
        return peerConnection?.connectionState() == PeerConnection.PeerConnectionState.CONNECTED &&
            dataChannel?.state() == DataChannel.State.OPEN
    }

    private fun simpleSdpObserver(tag: String) = object : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) {}
        override fun onSetSuccess() { Log.d(TAG, "$tag onSetSuccess") }
        override fun onCreateFailure(p0: String?) {}
        override fun onSetFailure(err: String?) { Log.e(TAG, "$tag onSetFailure: $err") }
    }

    fun release() {
        released = true
        cancelDisconnectGrace()
        stopHeartbeat()
        dataChannel?.close()
        dataChannel?.dispose()
        dataChannel = null
        peerConnection?.close()
        peerConnection?.dispose()
        // KHÔNG dispose `factory`: factory dùng chung, Service chịu trách nhiệm dispose.
    }
}
