package Com.hau.name

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Tự bật lại CameraStreamService sau khi máy khởi động lại hoặc app được cập nhật.
 * Chỉ bật lại nếu lần trước app đang chạy thật (KEY_SESSION_ACTIVE = true, tức chưa bấm Back/Kết thúc).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.getSharedPreferences(CameraActivity.PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(CameraActivity.KEY_SESSION_ACTIVE, false)) return
        val serviceIntent = Intent(context, CameraStreamService::class.java).apply {
            putExtra(CameraStreamService.EXTRA_ROOM_CODE, CameraActivity.loadRoomCode(context))
        }
        ContextCompat.startForegroundService(context, serviceIntent)
    }
}
