package Com.hau.name

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * MAN HINH DUY NHAT cua app: chi con khung nhap chu + nut "Dan".
 * Khong con camera, chup anh, gui/nhan tep, hien trang thai ket noi hay so may ket noi.
 *
 * Luong: (Android 13+) xin quyen THONG BAO -> ghi ma ghep noi CO DINH [FIXED_ROOM_CODE]
 * -> bat CameraStreamService (giu ket noi voi may tinh) -> khung nhap chi mo khoa khi da
 * ket noi may tinh (chua ket noi thi o nhap bi khoa va hien chu nhac ngay trong o).
 * Bam Back = thoat han + ngat ket noi.
 */
class CameraActivity : AppCompatActivity() {

    private var textSync: TextSyncController? = null
    private var started = false
    private val statusListenerHandler = Handler(Looper.getMainLooper())

    private val connectionStatusListener = object : CameraStreamService.ConnectionStatusListener {
        override fun onConnectionStatusChanged(connectedCount: Int, maxViewers: Int) {
            runOnUiThread { textSync?.setConnected(connectedCount > 0) }
        }
    }

    /** Service co the chua kip tao xong ngay sau startForegroundService() - thu lai vai lan
     *  cach nhau ngan de dang ky nghe trang thai NGAY KHI service san sang. */
    private val registerStatusListenerRunnable = object : Runnable {
        override fun run() {
            val service = CameraStreamService.instance
            if (service != null) {
                service.addConnectionStatusListener(connectionStatusListener)
            } else {
                statusListenerHandler.postDelayed(this, 300L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)
        textSync = TextSyncController(
            this,
            findViewById<EditText>(R.id.edit_input),
            findViewById<Button>(R.id.btn_paste)
        )
        textSync?.setConnected(false)
        requestNotificationPermissionThenStart()
    }

    private fun requestNotificationPermissionThenStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_CODE_PERMISSIONS
            )
        } else {
            startPairingAndService()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CODE_PERMISSIONS) return
        // Tu choi thong bao van chay binh thuong (chi khong thay thong bao) - khong can chan app.
        startPairingAndService()
    }

    /** Ma ghep noi CO DINH [FIXED_ROOM_CODE] (khop voi app "Nhan Nhap Lieu" tren may tinh). */
    private fun startPairingAndService() {
        if (started) return
        started = true
        val code = FIXED_ROOM_CODE
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_FIXED_CODE, code)
            .putBoolean(KEY_SESSION_ACTIVE, true)
            .putBoolean(KEY_CONSENT_GIVEN, true)
            .apply()

        val serviceIntent = Intent(this, CameraStreamService::class.java).apply {
            putExtra(CameraStreamService.EXTRA_ROOM_CODE, code)
        }
        ContextCompat.startForegroundService(this, serviceIntent)

        // Chi cap nhat 2 truong (KHONG ghi de ca node phong) de khong xoa danh sach may tinh dang cho.
        com.google.firebase.database.FirebaseDatabase.getInstance().reference
            .child("rooms").child(code).updateChildren(
                mapOf("status" to "waiting", "consentGivenAt" to System.currentTimeMillis())
            ).addOnFailureListener { e ->
                Toast.makeText(this, "Không thể ghi trạng thái phòng lên máy chủ: ${e.message}",
                    Toast.LENGTH_LONG).show()
            }
    }

    override fun onStart() {
        super.onStart()
        statusListenerHandler.post(registerStatusListenerRunnable)
    }

    override fun onStop() {
        super.onStop()
        statusListenerHandler.removeCallbacks(registerStatusListenerRunnable)
        CameraStreamService.instance?.removeConnectionStatusListener(connectionStatusListener)
    }

    override fun onDestroy() {
        super.onDestroy()
        textSync?.release()
        textSync = null
    }

    /** Bam Back = THOAT HAN app + NGAT KET NOI (dung dong bo, truoc khi finishAffinity). */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val service = CameraStreamService.instance
        if (service != null) {
            service.stopSharingNow()
        } else {
            startService(Intent(this, CameraStreamService::class.java).apply {
                action = CameraStreamService.ACTION_STOP_SHARING
            })
        }
        finishAffinity()
    }

    companion object {
        private const val REQUEST_CODE_PERMISSIONS = 2001
        const val PREFS_NAME = "home_camera"
        /** Mã ghép nối CỐ ĐỊNH, dùng chung với app máy tính. */
        const val FIXED_ROOM_CODE = "BANHTHITUNG"
        const val KEY_FIXED_CODE = "fixed_room_code"
        /** true khi phiên THỰC SỰ đang chạy — dùng bởi BootReceiver để tự khởi
         *  động lại CameraStreamService sau khi reboot/cập nhật app. */
        const val KEY_SESSION_ACTIVE = "session_active"
        const val KEY_CONSENT_GIVEN = "consent_given"
    }
}
