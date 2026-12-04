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
 * Day LED xanh duong (kieu gaming). Dang ket noi thanh cong -> cac bong LED sang xanh va
 * "chay" qua lai (hieu ung quet), co quang (glow). Chua ket noi -> LED tat (mo nhat).
 */
class LedStripView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val ledCount = 14
    private var lit = false
    private var phase = 0f // 0..1, dau sang chay qua lai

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

    /** true = da ket noi (LED sang + chay), false = tat. */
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
            if (!lit) {
                core.color = Color.parseColor("#26406BFF")
                canvas.drawCircle(cx, cy, r, core)
                continue
            }
            // do sang giam dan theo khoang cach toi dau sang -> duoi sang mem
            val d = abs(i - head)
            val k = (1f - d / 5f).coerceIn(0f, 1f)
            val a = 0.22f + 0.78f * k
            glow.color = Color.argb((a * 0.35f * 255).toInt(), 0x2E, 0xA8, 0xFF)
            canvas.drawCircle(cx, cy, r * 2.1f, glow)
            core.color = Color.argb((a * 255).toInt(), 0x2E + ((255 - 0x2E) * k * 0.6f).toInt(),
                0xA8 + ((255 - 0xA8) * k * 0.6f).toInt(), 0xFF)
            canvas.drawCircle(cx, cy, r, core)
        }
    }
}
