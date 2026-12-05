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
import Com.hau.name.webrtc.SignalingClient
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "CameraStreamService"

/** Số máy tính tối đa được phục vụ cùng lúc. */
private const val MAX_VIEWERS = 4

/** Trạng thái kết nối riêng của từng máy tính đang được phục vụ. */
private class ViewerConn(val viewerId: String) {
    var signalingClient: SignalingClient? = null
    var peerConnectionManager: PeerConnectionManager? = null
    var reconnectAttempt = 0
    var removed = false
    var reconnectRunnable: Runnable? = null
}

/**
 * Dịch vụ giữ kết nối với máy tính để gửi chữ quét được. CHẠY NỀN như bản trước: là foreground
 * service (có thông báo "Kết thúc"), giữ wake lock để CPU không ngủ, tự bật lại khi hệ thống
 * khởi động lại dịch vụ hoặc sau khi mở máy (BootReceiver). Nhờ vậy mở app ra là đã kết nối sẵn.
 * Dừng hẳn khi: bấm Back trong app, bấm "Kết thúc" ở thông báo, hoặc vuốt app khỏi đa nhiệm.
 *
 * Theo dõi danh sách máy tính (rooms/{code}/viewers) trên Firebase — mỗi máy tính xuất hiện được
 * cấp 1 PeerConnection RIÊNG (chỉ có DataChannel), tối đa [MAX_VIEWERS]. Một máy tính rớt mạng
 * thì chỉ kênh của máy đó tự kết nối lại (backoff), không ảnh hưởng các máy khác.
 */
class CameraStreamService : Service() {

    /** Lắng nghe số máy tính đang kết nối thành công, cập nhật real-time cho giao diện. */
    interface ConnectionStatusListener {
        fun onConnectionStatusChanged(connectedCount: Int)
    }
    private val statusListeners = java.util.concurrent.CopyOnWriteArrayList<ConnectionStatusListener>()

    /** Đăng ký lắng nghe — gọi lại NGAY với trạng thái hiện tại để giao diện không bị "trắng". */
    fun addConnectionStatusListener(listener: ConnectionStatusListener) {
        statusListeners.add(listener)
        listener.onConnectionStatusChanged(connectedViewerCount())
    }

    fun removeConnectionStatusListener(listener: ConnectionStatusListener) {
        statusListeners.remove(listener)
    }

    // Chỉ tính "đã kết nối" khi THỰC SỰ gửi được (PeerConnection + DataChannel đã mở).
    private fun connectedViewerCount(): Int =
        viewerConns.values.count { it.peerConnectionManager?.isReadyToSend() == true }

    private fun notifyStatusListeners() {
        val count = connectedViewerCount()
        handler.post { statusListeners.forEach { it.onConnectionStatusChanged(count) } }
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
        // Khi hệ thống tự bật lại dịch vụ (intent = null) thì dùng mã cố định.
        roomCode = intent?.getStringExtra(EXTRA_ROOM_CODE) ?: roomCode ?: CameraActivity.FIXED_ROOM_CODE
        val code = roomCode!!

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, buildNotification())
        }
        acquireWakeLock()

        if (!viewersWatchStarted) {
            viewersWatchStarted = true
            peerFactory = peerFactory ?: PeerConnectionManager.createFactory(this)
            watchViewers(code)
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
     * Theo dõi danh sách máy tính trên Firebase (rooms/{code}/viewers). Mỗi máy tính MỚI xuất
     * hiện được cấp 1 kênh kết nối riêng; máy tính rời hẳn thì dọn dẹp và giải phóng chỗ.
     *
     * Node nào KHÔNG có "present" là rác của máy tính đã tắt đột ngột (Firebase chỉ tự xoá
     * "present", không xoá cả node) — xoá ngay, không cấp kênh cho nó.
     */
    private fun watchViewers(code: String) {
        val ref = FirebaseDatabase.getInstance().reference.child("rooms").child(code).child("viewers")
        viewersListenerRef = ref
        val listener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, prevKey: String?) {
                val viewerId = snapshot.key ?: return
                if (viewerConns.containsKey(viewerId)) return
                if (!snapshot.hasChild("present")) {
                    Log.d(TAG, "Dọn viewer rác (không có 'present'): $viewerId")
                    snapshot.ref.removeValue()
                    return
                }
                if (viewerConns.size >= MAX_VIEWERS) {
                    Log.w(TAG, "Đã đủ $MAX_VIEWERS máy tính, bỏ qua máy mới: $viewerId")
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
                Log.d(TAG, "Máy tính $viewerId đã rời hẳn, giải phóng chỗ")
                notifyStatusListeners()
            }
            override fun onChildChanged(snapshot: DataSnapshot, prevKey: String?) {}
            override fun onChildMoved(snapshot: DataSnapshot, prevKey: String?) {}
            override fun onCancelled(error: DatabaseError) {
                // Thường do Firebase Rules chặn quyền đọc — ghi log để chẩn đoán qua Logcat.
                Log.e(TAG, "Mất quyền đọc rooms/$code/viewers - kiểm tra lại Firebase Database Rules: " +
                    "${error.code} ${error.message}")
            }
        }
        viewersChildListener = listener
        ref.addChildEventListener(listener)
    }

    private fun releaseConn(conn: ViewerConn) {
        conn.removed = true
        conn.reconnectRunnable?.let { handler.removeCallbacks(it) }
        conn.peerConnectionManager?.release()
        conn.signalingClient?.release()
    }

    /** Mở kênh WebRTC riêng cho 1 máy tính và gửi offer (chỉ có DataChannel). */
    private fun connectViewer(code: String, conn: ViewerConn) {
        if (stopping || conn.removed) return
        val factory = peerFactory ?: return

        // Chỉ xử lý sự kiện của ĐÚNG kênh hiện tại — sự kiện trễ từ kênh CŨ (đã release)
        // không được kích hoạt kết nối lại, nhất là huỷ mất kênh MỚI vừa dựng xong.
        var sigRef: SignalingClient? = null
        var pcmRef: PeerConnectionManager? = null
        val sigClient = SignalingClient(
            roomCode = code, viewerId = conn.viewerId,
            listener = object : SignalingClient.Listener {
                override fun onAnswerReceived(sdp: String) { conn.peerConnectionManager?.handleAnswer(sdp) }
                override fun onIceCandidateReceived(sdpMid: String, sdpMLineIndex: Int, candidate: String) {
                    conn.peerConnectionManager?.addIceCandidate(sdpMid, sdpMLineIndex, candidate)
                }
                override fun onRemoteDisconnected() {
                    if (conn.signalingClient !== sigRef) return
                    Log.d(TAG, "Máy tính ${conn.viewerId} mất kết nối tạm thời — sẽ tự nối lại")
                    scheduleReconnectForViewer(code, conn)
                }
            }
        )
        sigRef = sigClient
        conn.signalingClient = sigClient

        val pcm = PeerConnectionManager(
            factory = factory, signalingClient = sigClient,
            onConnected = {
                Log.d(TAG, "Đã kết nối với máy tính ${conn.viewerId}")
                conn.reconnectAttempt = 0
                conn.reconnectRunnable?.let { handler.removeCallbacks(it) }
                notifyStatusListeners()
            },
            onDisconnected = {
                if (conn.peerConnectionManager === pcmRef) {
                    Log.d(TAG, "Mất kết nối WebRTC với máy tính ${conn.viewerId} — sẽ tự nối lại")
                    scheduleReconnectForViewer(code, conn)
                }
            },
            // DataChannel thường mở SAU khi PeerConnection báo CONNECTED -> cập nhật lại giao diện.
            onChannelStateChanged = { notifyStatusListeners() }
        )
        pcmRef = pcm
        conn.peerConnectionManager = pcm
        pcm.init()
        pcm.startOffer()
        notifyStatusListeners()
    }

    /** Backoff riêng cho từng máy tính — 1 máy rớt mạng không ảnh hưởng các máy khác. */
    private fun scheduleReconnectForViewer(code: String, conn: ViewerConn) {
        if (stopping || conn.removed) return
        conn.peerConnectionManager?.release()
        conn.peerConnectionManager = null
        conn.signalingClient?.release()
        conn.signalingClient = null

        conn.reconnectRunnable?.let { handler.removeCallbacks(it) }
        val delay = minOf(
            BASE_RECONNECT_DELAY_MS * (1 shl conn.reconnectAttempt.coerceAtMost(5)),
            MAX_RECONNECT_DELAY_MS
        )
        conn.reconnectAttempt++
        conn.reconnectRunnable?.let { handler.postDelayed(it, delay) }
        notifyStatusListeners()
    }

    /** Chỉ đánh dấu phòng đã đóng và dọn danh sách máy tính — mã cố định KHÔNG bị xoá. */
    private fun markRoomEnded() {
        roomCode?.let { code ->
            val roomRef = FirebaseDatabase.getInstance().reference.child("rooms").child(code)
            roomRef.child("status").setValue("ended")
            roomRef.child("viewers").removeValue()
        }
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
