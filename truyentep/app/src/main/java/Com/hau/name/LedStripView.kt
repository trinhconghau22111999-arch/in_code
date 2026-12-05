package Com.hau.name

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.min

/**
 * Dãy LED 7 màu: đỏ, cam, vàng, lục, lam, chàm, tím (mỗi bóng một màu).
 * Đã kết nối -> các bóng sáng đúng màu của mình và có hiệu ứng quét qua lại kèm quầng sáng.
 * Chưa kết nối -> các bóng tắt (mờ, vẫn giữ màu của từng bóng).
 */
class LedStripView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val colors = intArrayOf(
        Color.parseColor("#FF3B30"), // đỏ
        Color.parseColor("#FF9500"), // cam
        Color.parseColor("#FFD60A"), // vàng
        Color.parseColor("#34C759"), // lục
        Color.parseColor("#32D2FF"), // lam
        Color.parseColor("#5E5CE6"), // chàm
        Color.parseColor("#BF5AF2")  // tím
    )
    private val ledCount = colors.size

    private var lit = false
    private var phase = 0f // 0..1, vị trí đầu hiệu ứng quét

    private val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CC050B1F") }
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    /** true = đã kết nối (LED sáng + quét), false = tắt. */
    fun setConnected(connected: Boolean) {
        if (lit == connected) return
        lit = connected
        if (lit && isAttachedToWindow) animator.start() else animator.cancel()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (lit) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, plate)

        val pad = h * 0.28f
        val slot = (w - 2 * pad) / ledCount
        val r = min(slot * 0.32f, h * 0.2f)
        val cy = h / 2f
        val head = phase * (ledCount - 1)

        for (i in 0 until ledCount) {
            val cx = pad + slot * (i + 0.5f)
            val c = colors[i]
            val red = Color.red(c)
            val green = Color.green(c)
            val blue = Color.blue(c)

            if (!lit) {
                core.color = Color.argb(0x40, red, green, blue)
                canvas.drawCircle(cx, cy, r, core)
                continue
            }
            // Bóng càng gần đầu hiệu ứng càng sáng; bóng xa thì mờ dần.
            val d = abs(i - head)
            val k = (1f - d / 3f).coerceIn(0f, 1f)
            val a = 0.25f + 0.75f * k

            glow.color = Color.argb((a * 0.35f * 255).toInt(), red, green, blue)
            canvas.drawCircle(cx, cy, r * 2.1f, glow)
            core.color = Color.argb((a * 255).toInt(), red, green, blue)
            canvas.drawCircle(cx, cy, r, core)
        }
    }
}
