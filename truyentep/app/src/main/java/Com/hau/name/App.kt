package Com.hau.name

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * App chỉ chạy khi đang mở: khi không còn màn hình nào của app hiện ra (bấm Home, tắt màn hình,
 * chuyển app khác, thoát) thì dừng hẳn dịch vụ kết nối với máy tính. Mở lại app là tự kết nối lại.
 * Chờ ngắn trước khi dừng để chuyển giữa các màn hình của app (vd. vào Cài đặt) không làm rớt kết nối.
 */
class App : Application() {

    private var startedCount = 0
    private val handler = Handler(Looper.getMainLooper())
    private val stopIfInBackground = Runnable {
        if (startedCount == 0) CameraStreamService.instance?.stopSharingNow()
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedCount++
                handler.removeCallbacks(stopIfInBackground)
            }

            override fun onActivityStopped(activity: Activity) {
                startedCount--
                if (startedCount <= 0) {
                    startedCount = 0
                    handler.postDelayed(stopIfInBackground, STOP_DELAY_MS)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private companion object {
        const val STOP_DELAY_MS = 700L
    }
}
