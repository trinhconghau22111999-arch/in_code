package Com.hau.name

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import Com.hau.name.webrtc.PeerConnectionManager
import Com.hau.name.webrtc.RoomDb
import Com.hau.name.webrtc.SignalingClient
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.ValueEventListener
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "CameraStreamService"

/**
 * Máy tính biến mất (không còn "present") quá khoảng này thì coi là KẾT NỐI MA:
 * xoá node của nó trên Firebase và giải phóng kênh. Máy tính quay lại trước thời hạn thì huỷ việc xoá.
 */
private const val STALE_VIEWER_MS = 45_000L

/** Mất kết nối: thử nối lại mỗi 3 giây, tối đa 30 giây. */
private const val RETRY_INTERVAL_MS = 3_000L
private const val RETRY_WINDOW_MS = 30_000L
private const val RETRY_MIN_ATTEMPTS = 3
private const val SLOW_RETRY_INTERVAL_MS = 20_000L

/** Mỗi lần đàm phán được chờ tối đa bấy nhiêu ms trước khi huỷ làm lại (3s quá ngắn: huỷ cả lúc đang nối dở). */
private const val HANDSHAKE_TIMEOUT_MS = 10_000L

/** Trạng thái kết nối riêng của từng máy tính đang được phục vụ. */
private class ViewerConn(val viewerId: String) {
    var signalingClient: SignalingClient? = null
    var peerConnectionManager: PeerConnectionManager? = null
    var reconnectAttempt = 0
    var removed = false
    var reconnectRunnable: Runnable? = null
    /** Hẹn giờ xoá kết nối ma; chỉ có khi máy tính đang vắng mặt (không còn "present"). */
    var staleRunnable: Runnable? = null
    /** Mốc bắt đầu chuỗi thử nối lại (0 = không đang thử). */
    var retryStartedAt: Long = 0L
    /** Bước hiện tại của kết nối với máy này (hiển thị trong hộp chẩn đoán). */
    var phase: String = "Chưa bắt đầu"
    var phaseAt: Long = System.currentTimeMillis()
}

/**
 * Dịch vụ giữ kết nối với máy tính để gửi chữ quét được. CHẠY NỀN: là foreground service
 * (có thông báo "Kết thúc"), giữ wake lock, tự bật lại khi hệ thống khởi động lại dịch vụ
 * hoặc sau khi mở máy (BootReceiver).
 * Dừng hẳn khi: bấm Back trong app, bấm "Kết thúc" ở thông báo, hoặc vuốt app khỏi đa nhiệm.
 *
 * Theo dõi danh sách máy tính (rooms/{code}/viewers) trên Firebase. Mỗi máy tính có 1 kênh WebRTC
 * riêng, KHÔNG giới hạn số lượng. Một máy tính rớt mạng chỉ tự kết nối lại (backoff) riêng của nó;
 * một máy tính vắng mặt quá [STALE_VIEWER_MS] sẽ bị xoá như kết nối ma.
 */
class CameraStreamService : Service() {

    /** Lắng nghe số máy tính đang kết nối thành công, cập nhật real-time cho giao diện. */
    interface ConnectionStatusListener {
        fun onConnectionStatusChanged(connectedCount: Int, summary: String)
    }
    private val statusListeners = java.util.concurrent.CopyOnWriteArrayList<ConnectionStatusListener>()

    /** Đăng ký lắng nghe — gọi lại NGAY với trạng thái hiện tại để giao diện không bị "trắng". */
    fun addConnectionStatusListener(listener: ConnectionStatusListener) {
        statusListeners.add(listener)
        listener.onConnectionStatusChanged(connectedViewerCount(), buildSummary())
    }

    fun removeConnectionStatusListener(listener: ConnectionStatusListener) {
        statusListeners.remove(listener)
    }

    // Chỉ tính "đã kết nối" khi THỰC SỰ gửi được (PeerConnection + DataChannel đã mở).
    private fun connectedViewerCount(): Int =
        viewerConns.values.count { it.peerConnectionManager?.isReadyToSend() == true }

    private fun notifyStatusListeners() {
        val count = connectedViewerCount()
        val summary = buildSummary()
        handler.post { statusListeners.forEach { it.onConnectionStatusChanged(count, summary) } }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val viewerConns = ConcurrentHashMap<String, ViewerConn>()
    private var viewersListenerRef: DatabaseReference? = null
    private var viewersChildListener: ChildEventListener? = null

    private var peerFactory: org.webrtc.PeerConnectionFactory? = null
    private var roomCode: String? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var stopping = false
    private var viewersWatchStarted = false
    private var sessionCleanedUp = false
    /** null = chưa biết; true/false theo trạng thái kết nối tới máy chủ Firebase. */
    private var firebaseOnline: Boolean? = null
    /** Lỗi quyền đọc phòng (Firebase Rules), null nếu bình thường. */
    private var rulesError: String? = null
    private var firebaseConnRef: DatabaseReference? = null
    private var firebaseConnListener: ValueEventListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SHARING) {
            stopSharingNow()
            return START_NOT_STICKY
        }
        // Mã phòng: lấy từ intent; nếu hệ thống tự bật lại (intent = null) thì dùng mã đã lưu trong máy.
        val code = intent?.getStringExtra(EXTRA_ROOM_CODE) ?: roomCode ?: CameraActivity.loadRoomCode(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, buildNotification())
        }
        acquireWakeLock()

        if (!viewersWatchStarted) {
            viewersWatchStarted = true
            roomCode = code
            peerFactory = peerFactory ?: PeerConnectionManager.createFactory(this)
            watchViewers(code)
            watchFirebaseStatus()
        } else if (code != roomCode) {
            // Người dùng vừa đổi mã kết nối: chuyển sang phòng mới ngay, không khởi động lại dịch vụ.
            switchRoom(code)
        }
        // Bị hệ thống giết thì tự bật lại để giữ kết nối sẵn.
        return START_STICKY
    }

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MayQuet:CameraStreamService").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun buildNotification(): android.app.Notification {
        val channelId = "may_quet_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channelId, getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, CameraStreamService::class.java).apply { action = ACTION_STOP_SHARING },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openIntent = PendingIntent.getActivity(
            this, 1, Intent(this, CameraActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText("Đang chạy nền")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Kết thúc", stopIntent)
            .build()
    }

    /**
     * Gửi chữ sang tất cả máy tính đang kết nối. Văn bản dài được tách thành nhiều tin nhỏ
     * (DataChannel đảm bảo đúng thứ tự). @return số máy tính nhận ĐỦ — 0 nghĩa là chưa gửi
     * được (chưa kết nối/mất kết nối giữa chừng) -> nơi gọi tự gửi lại sau.
     */
    fun sendText(text: String): Int {
        val targets = viewerConns.values.mapNotNull { it.peerConnectionManager }
            .filter { it.isReadyToSend() }
        if (targets.isEmpty()) return 0
        val chunks = splitTextForSending(text, 3000)
        var okCount = 0
        for (pcm in targets) {
            var allSent = true
            for (part in chunks) {
                val json = org.json.JSONObject().apply {
                    put("type", "text-edit")
                    put("ins", part)
                }.toString()
                if (!pcm.sendJsonMessage(json)) { allSent = false; break }
            }
            if (allSent) okCount++
        }
        return okCount
    }

    /** Gửi 1 tin JSON tới mọi máy tính đang nối (bàn phím, chuột). Gọi từ luồng nền. Trả về số máy đã nhận. */
    fun sendJson(json: String): Int {
        val targets = viewerConns.values.mapNotNull { it.peerConnectionManager }
            .filter { it.isReadyToSend() }
        var okCount = 0
        for (pcm in targets) if (pcm.sendJsonMessage(json)) okCount++
        return okCount
    }

    /** Tách chuỗi thành các đoạn <= [maxLen] ký tự, không cắt đôi cặp ký tự thay thế (emoji). */
    private fun splitTextForSending(text: String, maxLen: Int): List<String> {
        if (text.length <= maxLen) return listOf(text)
        val out = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            var end = minOf(i + maxLen, text.length)
            if (end < text.length && Character.isHighSurrogate(text[end - 1])) end--
            out.add(text.substring(i, end))
            i = end
        }
        return out
    }

    /**
     * Dừng NGAY LẬP TỨC, đồng bộ: đóng mọi kết nối, báo Firebase "ended" và dọn danh sách máy
     * tính. An toàn khi gọi nhiều lần.
     */
    fun stopSharingNow() {
        if (stopping) return
        stopping = true
        if (instance === this) instance = null
        cleanupSession()
        markRoomEnded()
        getSharedPreferences(CameraActivity.PREFS_NAME, MODE_PRIVATE).edit()
            .putBoolean(CameraActivity.KEY_SESSION_ACTIVE, false).apply()
        stopSelf()
    }

    /**
     * Đổi sang phòng [newCode]: ngắt mọi máy tính đang nối ở phòng cũ, dọn phòng cũ trên Firebase,
     * rồi theo dõi máy tính trong phòng mới. Máy tính ở phòng cũ sẽ tự mất kết nối.
     */
    private fun switchRoom(newCode: String) {
        Log.d(TAG, "Đổi mã phòng: $roomCode -> $newCode")
        viewersChildListener?.let { viewersListenerRef?.removeEventListener(it) }
        viewersChildListener = null
        viewersListenerRef = null
        viewerConns.values.forEach { releaseConn(it) }
        viewerConns.clear()
        markRoomEnded() // dọn phòng CŨ (roomCode vẫn là mã cũ tại thời điểm này)
        roomCode = newCode
        rulesError = null
        watchViewers(newCode)
        notifyStatusListeners()
    }

    /** Ref tới danh sách máy tính của phòng hiện tại. */
    private fun viewersRef(code: String): DatabaseReference =
        RoomDb.instance().reference.child("rooms").child(code).child("viewers")

    /**
     * Theo dõi danh sách máy tính trên Firebase (rooms/{code}/viewers). Mỗi máy tính MỚI xuất
     * hiện được cấp 1 kênh kết nối riêng; máy tính rời hẳn thì dọn dẹp.
     *
     * Node nào KHÔNG có "present" là rác của máy tính đã tắt đột ngột — xoá ngay, không cấp kênh.
     */
    private fun watchViewers(code: String) {
        val ref = viewersRef(code)
        viewersListenerRef = ref
        val listener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, prevKey: String?) {
                val viewerId = snapshot.key ?: return
                rulesError = null
                if (viewerConns.containsKey(viewerId)) return
                if (!snapshot.hasChild("present")) {
                    Log.d(TAG, "Dọn viewer rác (không có 'present'): $viewerId")
                    snapshot.ref.removeValue()
                    return
                }
                val conn = ViewerConn(viewerId)
                conn.reconnectRunnable = Runnable { if (!conn.removed) connectViewer(code, conn) }
                viewerConns[viewerId] = conn
                connectViewer(code, conn)
            }
            override fun onChildRemoved(snapshot: DataSnapshot) {
                val viewerId = snapshot.key ?: return
                val conn = viewerConns.remove(viewerId) ?: return
                releaseConn(conn)
                Log.d(TAG, "Máy tính $viewerId đã rời hẳn, giải phóng kênh")
                notifyStatusListeners()
            }
            override fun onChildChanged(snapshot: DataSnapshot, prevKey: String?) {}
            override fun onChildMoved(snapshot: DataSnapshot, prevKey: String?) {}
            override fun onCancelled(error: DatabaseError) {
                // Thường do Firebase Rules chặn quyền đọc — ghi log để chẩn đoán qua Logcat.
                Log.e(TAG, "Mất quyền đọc rooms/$code/viewers - kiểm tra lại Firebase Database Rules: " +
                    "${error.code} ${error.message}")
                rulesError = error.message ?: error.code.toString()
                notifyStatusListeners()
            }
        }
        viewersChildListener = listener
        ref.addChildEventListener(listener)
    }

    private fun releaseConn(conn: ViewerConn) {
        conn.removed = true
        conn.reconnectRunnable?.let { handler.removeCallbacks(it) }
        cancelStale(conn)
        conn.peerConnectionManager?.release()
        conn.signalingClient?.release()
        conn.peerConnectionManager = null
        conn.signalingClient = null
    }

    /** Mở kênh WebRTC riêng cho 1 máy tính và gửi offer (chỉ có DataChannel). */
    private fun connectViewer(code: String, conn: ViewerConn) {
        if (stopping || conn.removed) return
        val factory = peerFactory ?: return
        setPhase(conn, "Đang đàm phán (gửi offer)")

        // Chỉ xử lý sự kiện của ĐÚNG kênh hiện tại — sự kiện trễ từ kênh CŨ không được tác động kênh MỚI.
        var sigRef: SignalingClient? = null
        var pcmRef: PeerConnectionManager? = null
        val sigClient = SignalingClient(
            roomCode = code, viewerId = conn.viewerId,
            listener = object : SignalingClient.Listener {
                override fun onAnswerReceived(sdp: String) {
                    setPhase(conn, "Đã nhận trả lời, đang nối trực tiếp qua Wi-Fi")
                    conn.peerConnectionManager?.handleAnswer(sdp)
                }
                override fun onIceCandidateReceived(sdpMid: String, sdpMLineIndex: Int, candidate: String) {
                    conn.peerConnectionManager?.addIceCandidate(sdpMid, sdpMLineIndex, candidate)
                }
                override fun onRemoteDisconnected() {
                    if (conn.signalingClient !== sigRef) return
                    // Kênh trực tiếp vẫn đang chạy tốt thì "present" chỉ chớp tắt (máy tính tự ghi lại sau vài giây):
                    // KHÔNG được ngắt, nếu không máy tính sẽ báo mất kết nối rồi chờ lại liên tục.
                    if (conn.peerConnectionManager?.isReadyToSend() == true) {
                        Log.d(TAG, "present của ${conn.viewerId} chớp tắt nhưng kênh còn sống - bỏ qua")
                        return
                    }
                    Log.d(TAG, "Máy tính ${conn.viewerId} vắng mặt (present biến mất)")
                    setPhase(conn, "Máy tính vắng mặt - chờ quay lại")
                    onViewerPresenceLost(code, conn)
                }
                override fun onRemotePresent() {
                    if (conn.signalingClient !== sigRef) return
                    cancelStale(conn) // máy tính đã quay lại -> không xoá nữa
                }
            }
        )
        sigRef = sigClient
        conn.signalingClient = sigClient

        val pcm = PeerConnectionManager(
            factory = factory, signalingClient = sigClient,
            onConnected = {
                Log.d(TAG, "Đã kết nối với máy tính ${conn.viewerId}")
                setPhase(conn, "Đã kết nối")
                conn.reconnectAttempt = 0
                conn.retryStartedAt = 0L
                conn.reconnectRunnable?.let { handler.removeCallbacks(it) }
                notifyStatusListeners()
            },
            onDisconnected = {
                if (conn.peerConnectionManager === pcmRef) {
                    Log.d(TAG, "Mất kết nối WebRTC với máy tính ${conn.viewerId} — sẽ tự nối lại")
                    setPhase(conn, "Mất kết nối - đang thử nối lại")
                    scheduleReconnectForViewer(code, conn)
                }
            },
            onChannelStateChanged = { notifyStatusListeners() }
        )
        pcmRef = pcm
        conn.peerConnectionManager = pcm
        pcm.init()
        pcm.startOffer()
        // Mỗi lần thử: quá HANDSHAKE_TIMEOUT_MS vẫn chưa nối được thì huỷ và thử lại (trong tối đa 30 giây)
        handler.postDelayed({
            if (!conn.removed && conn.peerConnectionManager === pcm && !pcm.isReadyToSend()) {
                scheduleReconnectForViewer(code, conn)
            }
        }, HANDSHAKE_TIMEOUT_MS)
        notifyStatusListeners()
    }

    /** Máy tính vắng mặt: nối lại theo backoff, và hẹn giờ xoá nếu nó không quay lại. */
    private fun onViewerPresenceLost(code: String, conn: ViewerConn) {
        if (stopping || conn.removed) return
        scheduleReconnectForViewer(code, conn)
    }

    private fun cancelStale(conn: ViewerConn) {
        conn.staleRunnable?.let { handler.removeCallbacks(it) }
        conn.staleRunnable = null
    }

    /** Xoá kết nối ma: gỡ khỏi danh sách, giải phóng kênh và xoá node của máy tính trên Firebase. */
    private fun removeStaleViewer(code: String, conn: ViewerConn) {
        if (stopping || conn.removed) return
        Log.w(TAG, "Máy tính ${conn.viewerId} không quay lại sau ${STALE_VIEWER_MS / 1000}s — xoá kết nối ma")
        viewerConns.remove(conn.viewerId, conn)
        releaseConn(conn)
        viewersRef(code).child(conn.viewerId).removeValue()
        notifyStatusListeners()
    }

    /**
     * Backoff riêng cho từng máy tính. Việc giải phóng PeerConnection được ĐƯA SANG luồng chính
     * (không làm trong callback của WebRTC) để tránh treo/crash khi dispose.
     */
    /**
     * Mất kết nối: thử nối lại với CÙNG phòng mỗi 3 giây (ít nhất 3 lần thật, và trong 30 giây).
     * Quá mức đó vẫn chưa nối được: thử thưa hơn (mỗi 20 giây) cho tới khi nối được hoặc máy tính rời hẳn khỏi Firebase
     * (không còn xoá nhánh của máy tính, tránh bỏ cuộc khi điện thoại vừa thức dậy sau khi ngủ sâu).
     */
    private fun scheduleReconnectForViewer(code: String, conn: ViewerConn) {
        if (stopping || conn.removed) return
        val now = System.currentTimeMillis()
        if (conn.retryStartedAt == 0L) conn.retryStartedAt = now

        val oldPcm = conn.peerConnectionManager
        val oldSig = conn.signalingClient
        conn.peerConnectionManager = null
        conn.signalingClient = null
        handler.post {
            oldPcm?.release()
            oldSig?.release()
        }
        conn.reconnectRunnable?.let { handler.removeCallbacks(it) }

        // Khong bo cuoc: may ngu sau (Doze) roi thuc day thi dong ho da qua 30s nhung chua he thu lan nao.
        // Phai thu it nhat RETRY_MIN_ATTEMPTS lan that; het cua so 30s thi thu thua hon (SLOW_RETRY_INTERVAL_MS), khong xoa nhanh cua may tinh.
        conn.reconnectAttempt++
        val fast = now - conn.retryStartedAt < RETRY_WINDOW_MS || conn.reconnectAttempt <= RETRY_MIN_ATTEMPTS
        val delayMs = if (fast) RETRY_INTERVAL_MS else SLOW_RETRY_INTERVAL_MS

        conn.reconnectRunnable?.let { handler.postDelayed(it, delayMs) }
        notifyStatusListeners()
    }

    /** Chỉ đánh dấu phòng đã đóng và dọn danh sách máy tính — mã phòng KHÔNG bị xoá. */
    private fun markRoomEnded() {
        roomCode?.let { code ->
            val roomRef = RoomDb.instance().reference.child("rooms").child(code)
            roomRef.child("status").setValue("ended")
            roomRef.child("viewers").removeValue()
        }
    }

    /** Ghi bước hiện tại của 1 máy tính (dùng cho hộp chẩn đoán). */
    private fun setPhase(conn: ViewerConn, text: String) {
        conn.phase = text
        conn.phaseAt = System.currentTimeMillis()
        notifyStatusListeners()
    }

    /** Theo dõi kết nối tới máy chủ Firebase, để báo "không có Internet" thay vì im lặng. */
    private fun watchFirebaseStatus() {
        val ref = RoomDb.instance().getReference(".info/connected")
        val l = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                firebaseOnline = snapshot.getValue(Boolean::class.java) == true
                notifyStatusListeners()
            }
            override fun onCancelled(error: DatabaseError) {}
        }
        firebaseConnRef = ref
        firebaseConnListener = l
        ref.addValueEventListener(l)
    }

    /** Một dòng tóm tắt, hiển thị ngay trong ô quét. */
    fun buildSummary(): String {
        val n = connectedViewerCount()
        return when {
            n > 0 -> "Đã kết nối $n máy tính - sẵn sàng quét"
            firebaseOnline == false -> "Không kết nối được máy chủ - kiểm tra Internet (chạm thanh đèn để xem)"
            rulesError != null -> "Firebase từ chối quyền đọc phòng (chạm thanh đèn để xem)"
            viewerConns.isEmpty() -> "Chưa thấy máy tính nào trong phòng (chạm thanh đèn để xem)"
            else -> "Đang kết nối với máy tính... (chạm thanh đèn để xem)"
        }
    }

    /** Nội dung đầy đủ cho hộp chẩn đoán, khi chạm vào thanh đèn. */
    fun diagnosticsText(): String {
        val sb = StringBuilder()
        sb.append("Máy chủ Firebase: ")
        sb.append(when (firebaseOnline) {
            true -> "đã kết nối"
            false -> "CHƯA kết nối"
            null -> "đang kiểm tra"
        }).append('\n')
        sb.append("Quyền đọc phòng ").append(roomCode ?: "-").append(": ")
        sb.append(rulesError ?: "OK").append('\n')
        sb.append("Máy tính: ").append(if (connectedViewerCount() > 0) "Đã kết nối" else "Chưa kết nối")
        return sb.toString()
    }

    /** Chặn dọn dẹp 2 lần (stopSharingNow() rồi onDestroy()) để không giải phóng trùng. */
    private fun cleanupSession() {
        if (sessionCleanedUp) return
        sessionCleanedUp = true
        viewerConns.values.forEach { releaseConn(it) }
        viewerConns.clear()
        viewersChildListener?.let { viewersListenerRef?.removeEventListener(it) }
        viewersChildListener = null
        viewersListenerRef = null

        firebaseConnListener?.let { firebaseConnRef?.removeEventListener(it) }
        firebaseConnListener = null
        peerFactory?.dispose()
        peerFactory = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        notifyStatusListeners()
    }

    /** Vuốt app khỏi đa nhiệm = thoát hẳn: tắt kết nối + dọn phòng trên Firebase (mã cố định giữ nguyên). */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!stopping) {
            stopping = true
            if (instance === this) instance = null
            cleanupSession()
            markRoomEnded()
            getSharedPreferences(CameraActivity.PREFS_NAME, MODE_PRIVATE).edit()
                .putBoolean(CameraActivity.KEY_SESSION_ACTIVE, false).apply()
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        // Hệ thống dừng dịch vụ: chỉ dọn tài nguyên (KHÔNG xoá máy tính trên Firebase) để lần bật lại nối ngay.
        stopping = true
        cleanupSession()
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ROOM_CODE = "extra_room_code"
        const val ACTION_STOP_SHARING = "action_stop_sharing"
        private const val NOTIF_ID = 43

        private const val BASE_RECONNECT_DELAY_MS = 2000L
        private const val MAX_RECONNECT_DELAY_MS = 30_000L

        /** Dịch vụ đang chạy (null nếu chưa bật/đã dừng). */
        @Volatile var instance: CameraStreamService? = null
            private set
    }
}
