package Com.hau.name

import android.os.Handler
import android.os.Looper
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Chi GUI MA DA QUET sang may tinh (kem Enter) va hien ma do len o chi doc.
 * Khong co nhap tay: moi noi dung di qua day deu den tu viec quet ma.
 */
class ScanOutputController(private val output: TextView) {

    private val executor = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())
    @Volatile private var released = false

    /** Như setConnected, nhưng ô trống hiện [text] (tóm tắt trạng thái) thay vì câu mặc định. */
    fun setStatus(connected: Boolean, text: String) {
        output.alpha = if (connected) 1f else 0.4f
        output.hint = if (connected) "Quét mã để gửi sang máy tính" else text
    }

    fun setConnected(connected: Boolean) {
        output.alpha = if (connected) 1f else 0.4f
        output.hint = if (connected) "Quét mã để gửi sang máy tính" else "Chưa kết nối máy tính - chưa quét được"
    }

    /** Gui ma (kem xuong dong = Enter) sang may tinh tren luong nen. [onResult] chay tren luong chinh. */
    fun send(content: String, onResult: (Boolean) -> Unit) {
        executor.execute {
            // Kenh dang chap chon (vua ket noi/noi lai) -> tu thu lai toi da ~3 giay.
            var sent = 0
            var attempt = 0
            while (!released) {
                sent = runCatching {
                    CameraStreamService.instance?.sendText(content + "\n") ?: 0
                }.getOrDefault(0)
                if (sent > 0 || ++attempt >= 20) break
                try { Thread.sleep(150L) } catch (e: InterruptedException) { break }
            }
            uiHandler.post { if (!released) onResult(sent > 0) }
        }
    }

    /** Hien ma vua gui thanh cong len o chi doc. */
    fun show(content: String) {
        output.text = content
    }

    fun release() {
        released = true
        uiHandler.removeCallbacksAndMessages(null)
        executor.shutdown()
    }
}
