package Com.hau.name

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Phan hoi khi QUET THANH CONG: rung + tieng bip. Moi thu co muc 0..100 (thanh keo o Cai dat);
 * muc 0 = tat hoan toan (khong rung / khong keu).
 * Tieng bip duoc tao san (giu ToneGenerator) de keu NGAY LAP TUC, khong tre.
 */
class ScanFeedback(context: Context) {

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }.getOrNull()

    init { reload() }

    /** Doc lai muc am luong tu Cai dat (goi khi quay lai man quet). */
    fun reload() {
        tone?.release()
        tone = createTone(getBeepLevel(appContext))
    }

    /** Goi NGAY khi doc duoc 1 ma (khong cho ket qua gui). */
    fun onScanSuccess() {
        playBeep(tone)
        playVibrate(getVibrateLevel(appContext))
    }

    /** Phản hồi khi BẤM PHÍM bàn phím: cùng mức bíp/rung với Cài đặt quét, nhưng ngắn hơn để gõ nhanh. */
    fun onKeyPress() {
        playBeep(tone, KEY_BEEP_MS)
        playVibrate(getVibrateLevel(appContext), KEY_VIBRATE_MS)
    }

    fun previewBeep(level: Int) {
        val t = createTone(level) ?: return
        playBeep(t)
        handler.postDelayed({ runCatching { t.release() } }, 400L)
    }

    fun previewVibrate(level: Int) = playVibrate(level)

    fun release() {
        handler.removeCallbacksAndMessages(null)
        tone?.release()
        tone = null
    }

    private fun createTone(level: Int): ToneGenerator? {
        if (level <= 0) return null
        return runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, level.coerceIn(1, 100)) }.getOrNull()
    }

    private fun playBeep(t: ToneGenerator?, ms: Int = BEEP_MS) {
        runCatching { t?.startTone(ToneGenerator.TONE_PROP_BEEP, ms) }
    }

    private fun playVibrate(level: Int, ms: Long = VIBRATE_MS) {
        val v = vibrator ?: return
        if (level <= 0) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (v.hasAmplitudeControl()) {
                    // Cuong do rung that su: bien do 1..255 theo thanh keo.
                    val amp = (level * 255 / 100).coerceIn(1, 255)
                    v.vibrate(VibrationEffect.createOneShot(ms, amp))
                } else {
                    // May khong chinh duoc cuong do -> thanh keo doi thoi gian rung.
                    val dur = (20 + level * 130 / 100).toLong()
                    v.vibrate(VibrationEffect.createOneShot(dur, VibrationEffect.DEFAULT_AMPLITUDE))
                }
            } else {
                @Suppress("DEPRECATION")
                v.vibrate((20 + level * 130 / 100).toLong())
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "scan_feedback_settings"
        private const val KEY_VIBRATE = "vibrate_level"
        private const val KEY_BEEP = "beep_level"
        const val DEFAULT_LEVEL = 50
        private const val BEEP_MS = 120
        private const val VIBRATE_MS = 60L
        private const val KEY_BEEP_MS = 40
        private const val KEY_VIBRATE_MS = 25L

        private fun prefs(c: Context) = c.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun getVibrateLevel(c: Context): Int = prefs(c).getInt(KEY_VIBRATE, DEFAULT_LEVEL)
        fun setVibrateLevel(c: Context, v: Int) { prefs(c).edit().putInt(KEY_VIBRATE, v.coerceIn(0, 100)).apply() }

        fun getBeepLevel(c: Context): Int = prefs(c).getInt(KEY_BEEP, DEFAULT_LEVEL)
        fun setBeepLevel(c: Context, v: Int) { prefs(c).edit().putInt(KEY_BEEP, v.coerceIn(0, 100)).apply() }
    }
}
