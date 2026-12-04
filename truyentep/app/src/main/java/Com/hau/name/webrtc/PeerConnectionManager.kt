package Com.hau.name.webrtc

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoDecoderFactory
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

private const val TAG = "PeerConnectionManager"

// Bitrate cho track video màn hình (Máy B -> Máy A). 1280px cạnh dài @20fps không cần quá cao;
// đặt trần vừa phải để tránh nghẽn khi đi qua TURN relay trên mạng di động, đồng thời đặt sàn
// đủ để chữ trên màn hình còn đọc được khi mạng tốt.
private const val MAX_VIDEO_BITRATE_BPS = 2_000_000
private const val MIN_VIDEO_BITRATE_BPS = 300_000

// Gui tep/anh qua DataChannel: kich thuoc 1 doan - nang tu 16KB len 64KB. Ca 2 dau (dien
// thoai va app Qrtuxa may tinh) deu la native WebRTC (khong phai trinh duyet), nen khong bi
// gioi han 16KB cua mot so trinh duyet cu - 64KB van nam rat sau duoi gioi han message SCTP
// thong thuong (256KB+) nhung giam dang ke so lan goi send()/JNI overhead so voi 16KB, giup
// truyen anh/tep NHANH HON RO RET voi CUNG mot noi dung goc (KHONG nen/giam do phan giai anh -
// van gui du 100% byte goc cua anh, chi thay doi cach CHIA NHO de truyen di).
private const val FILE_CHUNK_SIZE = 64 * 1024

// Kiem soat luong (flow control) khi gui: KHONG bom tat ca cac doan vao kenh lien tuc khong
// ngung nghi - lam vay se lam hang doi gui noi bo cua SCTP phinh to khong kiem soat (buffered
// amount tang vot), gay ra dung/giat cuc bo va trong truong hop xau co the vuot gioi han bo dem
// cua thu vien WebRTC khien kenh bi dong giua chung (gui that bai). Thay vao do: cho gui doan
// tiep theo khi luong dang cho gui (bufferedAmount) giam xuong duoi muc thap - dung ki thuat
// nay giup toc do gui bam sat toc do THUC TE cua duong truyen (nhanh nhat co the ma van an
// toan), giong y het cach video stream tu dieu chinh theo bang thong thay vi gui du lieu tho bao.
private const val BUFFERED_AMOUNT_HIGH_WATERMARK = 1L * 1024 * 1024 // 1MB: tam dung khi vuot qua
private const val BUFFERED_AMOUNT_LOW_WATERMARK = 256L * 1024        // 256KB: gui tiep khi da xuong duoi
private const val DATA_CHANNEL_LABEL = "filetransfer"

// Heartbeat qua DataChannel: connectionState/readyState cua WebRTC co the KHONG chuyen
// sang disconnected/failed dung luc du duong truyen thuc te da "treo" (hay gap khi doi
// mang di dong wifi<->4G, NAT/CGNAT timeout ngam) - luc do ca 2 phia deu khong biet de tu
// noi lai. Gui 1 goi tin nho dinh ky de phia may tinh co cach xac nhan "du lieu THUC SU con
// chay qua" thay vi chi dua vao trang thai bao cao boi API.
private const val HEARTBEAT_INTERVAL_MS = 5000L
// Cho toi da bay nhieu ms de ICE tu hoi phuc tu DISCONNECTED truoc khi dung lai ket noi.
private const val DISCONNECT_GRACE_MS = 8000L

/** ICE servers dùng STUN công khai của Google + TURN dự phòng nếu 2 máy khác mạng LAN. */
private val ICE_SERVERS: List<PeerConnection.IceServer> = if (LanOnly.ENABLED) emptyList() else listOf(
    PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
    PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
    PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer(),
    // TURN dự phòng — bắt buộc khi 2 máy ở sau CGNAT (mạng di động 4G/5G thường gặp),
    // vì lúc đó STUN không đủ để tìm đường kết nối trực tiếp, cần relay qua TURN.
    // Đây là TURN công khai miễn phí (Open Relay Project - metered.ca) dùng để demo/test;
    // triển khai thật lâu dài nên tự dựng coturn hoặc dùng dịch vụ TURN trả phí ổn định hơn.
    PeerConnection.IceServer.builder("turn:openrelay.metered.ca:80")
        .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer(),
    PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443")
        .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer(),
    PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443?transport=tcp")
        .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer()
)

/**
 * Bọc toàn bộ WebRTC PeerConnection lifecycle.
 *
 * [isHost] = true  → Máy B: tạo video track từ ScreenCapture rồi gửi offer
 * [isHost] = false → Máy A: nhận video track rồi render lên [remoteSink]
 */
class PeerConnectionManager(
    val factory: PeerConnectionFactory,
    private val isHost: Boolean,
    private val signalingClient: SignalingClient,
    /** Null trên Máy B (không cần render video của mình), non-null trên Máy A. */
    private val remoteSink: VideoSink? = null,
    private val onConnected: () -> Unit = {},
    private val onDisconnected: () -> Unit = {},
    /** Goi khi DataChannel doi trang thai (mo/dong). Co the chay tren luong cua WebRTC. */
    private val onChannelStateChanged: () -> Unit = {}
) {
    @Volatile private var released = false
    private var peerConnection: PeerConnection? = null
    private var localVideoTrack: VideoTrack? = null
    private var remoteVideoTrack: VideoTrack? = null
    // Kenh gui tep/anh - TACH BIET hoan toan voi video track o tren, dung song
    // song (khong thay the) theo dung yeu cau giu ca 2 tinh nang. Luon do BEN
    // NAY (May B - dien thoai) tao ra trong init(), bat ke isHost la gi, vi
    // dien thoai luon la ben CHU DONG gui tep/anh.
    private var dataChannel: DataChannel? = null
    /** Dung de sendFile() cho (Object.wait) toi khi onBufferedAmountChange() bao buffer da
     *  giam xuong duoi muc thap - xem BUFFERED_AMOUNT_*_WATERMARK o tren. */
    private val bufferedAmountLock = Object()

    // Heartbeat - xem ghi chu o HEARTBEAT_INTERVAL_MS. Chi dung o phia isHost (dien thoai),
    // vi day la ben tao dataChannel.
    private val heartbeatHandler = Handler(Looper.getMainLooper())
    private var heartbeatRunnable: Runnable? = null

    // Thoi gian cho DISCONNECTED tu hoi phuc truoc khi coi la mat ket noi that.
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
                    } catch (e: Exception) { /* kenh vua dong giua chung - bo qua, se tu dung o lan sau */ }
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

    /** Track video nhận được từ phía bên kia (chỉ có ý nghĩa khi [isHost] = false). */
    fun remoteVideoTrackOrNull(): VideoTrack? = remoteVideoTrack

    companion object {
        /**
         * Tạo 1 PeerConnectionFactory dùng chung cho nhiều PeerConnectionManager (vd. khi Máy A
         * kết nối nhiều Máy Camera cùng lúc) — tránh khởi tạo lại native encoder/decoder nhiều lần.
         * Gọi 1 lần, tự dispose ở nơi gọi khi không cần nữa.
         */
        fun createFactory(context: Context, eglBase: EglBase): PeerConnectionFactory {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
            val videoEncoderFactory: VideoEncoderFactory =
                DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
            val videoDecoderFactory: VideoDecoderFactory =
                DefaultVideoDecoderFactory(eglBase.eglBaseContext)
            return PeerConnectionFactory.builder()
                .setVideoEncoderFactory(videoEncoderFactory)
                .setVideoDecoderFactory(videoDecoderFactory)
                .createPeerConnectionFactory()
        }
    }

    /** Khởi tạo PeerConnection và bắt đầu lắng nghe signaling. */
    fun init() {
        val rtcConfig = PeerConnection.RTCConfiguration(ICE_SERVERS).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        peerConnection = factory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                if (LanOnly.ENABLED && !LanOnly.isLanCandidate(candidate.sdp)) return
                signalingClient.sendIceCandidate(
                    candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp
                )
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                Log.d(TAG, "PeerConnection state: $newState")
                when (newState) {
                    PeerConnection.PeerConnectionState.CONNECTED -> {
                        // Co the la tu DISCONNECTED tu hoi phuc -> huy lich ngat
                        cancelDisconnectGrace()
                        signalingClient.markConnected()
                        onConnected()
                    }
                    // DISCONNECTED la trang thai TAM THOI cua WebRTC (mat vai goi tin STUN
                    // trong ~2-5s, vd luc may ban CPU/radio khi chup anh) va thuong TU
                    // HOI PHUC thanh CONNECTED. Truoc day ngat+dung lai ket noi NGAY ->
                    // cu bam chup la rot ~2s roi noi lai. Gio cho them mot khoang; chi
                    // khi qua han van chua phuc hoi moi tinh la mat ket noi that.
                    PeerConnection.PeerConnectionState.DISCONNECTED -> startDisconnectGrace()
                    PeerConnection.PeerConnectionState.FAILED -> {
                        cancelDisconnectGrace()
                        onDisconnected()
                    }
                    else -> {}
                }
            }

            override fun onTrack(transceiver: org.webrtc.RtpTransceiver?) {
                // Máy A nhận video track từ Máy B
                val track = transceiver?.receiver?.track() ?: return
                if (track is VideoTrack) {
                    remoteVideoTrack = track
                    if (remoteSink != null) track.addSink(remoteSink)
                }
            }

            // Stub callbacks bắt buộc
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
        }) ?: throw IllegalStateException("Không tạo được PeerConnection — kiểm tra ICE server")

        // Cài sẵn transceiver để nhận video từ Máy B (cần trước khi tạo offer/answer)
        if (!isHost) {
            peerConnection?.addTransceiver(
                org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                org.webrtc.RtpTransceiver.RtpTransceiverInit(
                    org.webrtc.RtpTransceiver.RtpTransceiverDirection.RECV_ONLY
                )
            )
        }

        // Kenh gui tep/anh - THEM VAO SONG SONG voi video track, khong thay
        // the. May B (dien thoai, isHost=true) luon la ben tao kenh nay, vi
        // no luon la ben chu dong gui tep/anh sang may tinh. Tao TRUOC khi
        // goi createOffer() de kenh nay duoc dua vao chinh phien dam phan
        // SDP dau tien (khong can dam phan lai/renegotiate ve sau).
        if (isHost) {
            val init = DataChannel.Init().apply { ordered = true }
            dataChannel = peerConnection?.createDataChannel(DATA_CHANNEL_LABEL, init)
            // Bao thuc dong bo (Object.notify) moi khi bufferedAmount() giam xuong - dung de
            // sendFile() cho HIEU QUA (khong busy-poll ton CPU) thay vi Thread.sleep() lap lai.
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
                override fun onMessage(buffer: DataChannel.Buffer) {
                    handleIncomingDataChannelMessage(buffer)
                }
                override fun onBufferedAmountChange(previousAmount: Long) {
                    // Luu y: tham so la luong TRUOC do (previousAmount), khong phai luong hien
                    // tai - phai tu doc lai dataChannel?.bufferedAmount() de biet luong THUC TE
                    // bay gio con lai bao nhieu.
                    if ((dataChannel?.bufferedAmount() ?: 0L) <= BUFFERED_AMOUNT_LOW_WATERMARK) {
                        synchronized(bufferedAmountLock) { bufferedAmountLock.notifyAll() }
                    }
                }
            })
        }

        signalingClient.start()
    }

    /**
     * Thêm video track từ ScreenCapture vào PeerConnection rồi gửi offer.
     * Chỉ gọi trên Máy B sau khi đã có [videoSource].
     */
    fun addVideoTrackAndOffer(videoSource: VideoSource) {
        localVideoTrack = factory.createVideoTrack("screen_track", videoSource)
        val sender = peerConnection?.addTrack(localVideoTrack!!, listOf("screen_stream"))
        sender?.let { configureVideoEncoding(it) }
        createAndSendOffer()
    }

    /**
     * Gửi offer CHỈ với DataChannel để truyền tệp/ảnh - KHÔNG kèm video track. Dùng cho
     * app điện thoại này (chỉ chụp & gửi tệp theo yêu cầu, không stream camera liên tục) -
     * thay cho addVideoTrackAndOffer() ở trên (giữ lại hàm đó cho mục đích khác nếu cần).
     */
    fun startFileTransferOffer() {
        createAndSendOffer()
    }

    /**
     * Giới hạn bitrate tối đa cho track video màn hình. Không set thì WebRTC có thể ước lượng
     * bitrate ban đầu quá cao so với thực tế mạng di động/TURN relay, gây nghẽn hàng đợi gửi
     * và làm hình ảnh về Máy A bị lag/khựng thay vì hạ chất lượng mượt mà theo băng thông.
     * MAINTAIN_FRAMERATE: khi băng thông không đủ, ưu tiên giữ tốc độ khung hình (đỡ giật/lag,
     * đúng nhu cầu điều khiển từ xa) và chấp nhận giảm độ phân giải trước.
     */
    private fun configureVideoEncoding(sender: org.webrtc.RtpSender) {
        val params = sender.parameters
        if (params.encodings.isNotEmpty()) {
            val encoding = params.encodings[0]
            encoding.maxBitrateBps = MAX_VIDEO_BITRATE_BPS
            encoding.minBitrateBps = MIN_VIDEO_BITRATE_BPS
        }
        params.degradationPreference = org.webrtc.RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
        sender.parameters = params
    }

    /** Nhận offer từ Máy B, set remote description rồi tạo answer. */
    fun handleOffer(sdp: String) {
        val sessionDescription = SessionDescription(SessionDescription.Type.OFFER, sdp)
        peerConnection?.setRemoteDescription(simpleSdpObserver("setRemoteDesc(offer)"), sessionDescription)
        peerConnection?.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(answer: SessionDescription) {
                peerConnection?.setLocalDescription(simpleSdpObserver("setLocalDesc(answer)"), answer)
                signalingClient.sendAnswer(answer.description)
            }
            override fun onCreateFailure(err: String?) { Log.e(TAG, "createAnswer fail: $err") }
            override fun onSetSuccess() {}
            override fun onSetFailure(err: String?) {}
        }, MediaConstraints())
    }

    /** Nhận answer từ Máy A, set remote description. */
    fun handleAnswer(sdp: String) {
        val sessionDescription = SessionDescription(SessionDescription.Type.ANSWER, sdp)
        peerConnection?.setRemoteDescription(simpleSdpObserver("setRemoteDesc(answer)"), sessionDescription)
    }

    fun addIceCandidate(sdpMid: String, sdpMLineIndex: Int, candidate: String) {
        if (LanOnly.ENABLED && !LanOnly.isLanCandidate(candidate)) return
        peerConnection?.addIceCandidate(IceCandidate(sdpMid, sdpMLineIndex, candidate))
    }

    /** App KHONG con nhan/gui tep: moi tin nhan den tu may tinh deu bi bo qua. */
    private fun handleIncomingDataChannelMessage(@Suppress("UNUSED_PARAMETER") buffer: DataChannel.Buffer) {
        // bo qua
    }

    /** Gui 1 tin nhan JSON (chuoi) qua DataChannel - dung cho tinh nang nhap chu tu dien
     *  thoai. Cho nhe neu bo dem gui dang day (vd dan van ban rat dai). true = da gui. */
    fun sendJsonMessage(json: String): Boolean {
        val channel = dataChannel ?: return false
        if (!isReadyToSendFile()) return false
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

    /** true neu ca PeerConnection va DataChannel deu dang san sang de gui tep. */
    fun isReadyToSendFile(): Boolean {
        if (released) return false
        return peerConnection?.connectionState() == PeerConnection.PeerConnectionState.CONNECTED &&
            dataChannel?.state() == DataChannel.State.OPEN
    }

    private fun createAndSendOffer() {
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
        localVideoTrack?.dispose()
        dataChannel?.close()
        dataChannel?.dispose()
        dataChannel = null
        peerConnection?.close()
        peerConnection?.dispose()
        // KHÔNG dispose `factory` ở đây nữa — factory dùng chung, nơi tạo ra nó (Service)
        // chịu trách nhiệm dispose khi không còn phiên nào dùng tới.
    }
}
