package Com.hau.name

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Dãy LED liền một thanh, chuyển màu mượt qua 7 màu: đỏ, cam, vàng, lục, lam, chàm, tím.
 * Đã kết nối -> thanh sáng đầy đủ, có một vệt sáng chạy qua lại và quầng sáng.
 * Chưa kết nối -> thanh mờ.
 */
class LedStripView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val stops = intArrayOf(
        Color.parseColor("#FF3B30"), // đỏ
        Color.parseColor("#FF9500"), // cam
        Color.parseColor("#FFD60A"), // vàng
        Color.parseColor("#34C759"), // lục
        Color.parseColor("#32D2FF"), // lam
        Color.parseColor("#5E5CE6"), // chàm
        Color.parseColor("#BF5AF2")  // tím
    )

    private var lit = false
    private var phase = 0f // 0..1, vị trí vệt sáng

    private val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CC050B1F") }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val plateRect = RectF()
    private val barRect = RectF()

    private var barShader: LinearGradient? = null
    private var shaderLeft = -1f
    private var shaderRight = -1f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1800L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    /** true = đã kết nối (thanh sáng + vệt chạy), false = thanh mờ. */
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

        plateRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(plateRect, h / 2f, h / 2f, plate)

        // Thanh LED liền: nằm giữa, cách mép trái/phải một khoảng.
        val left = h * 0.28f
        val right = w - h * 0.28f
        val top = h * 0.36f
        val bottom = h * 0.64f
        val radius = (bottom - top) / 2f
        barRect.set(left, top, right, bottom)

        // Gradient 7 màu theo chiều ngang (tạo lại khi đổi kích thước).
        if (barShader == null || shaderLeft != left || shaderRight != right) {
            barShader = LinearGradient(left, 0f, right, 0f, stops, null, Shader.TileMode.CLAMP)
            shaderLeft = left
            shaderRight = right
        }

        if (lit) {
            // Quầng sáng phía sau thanh.
            glow.shader = barShader
            glow.maskFilter = BlurMaskFilter(h * 0.35f, BlurMaskFilter.Blur.NORMAL)
            glow.alpha = 140
            canvas.drawRoundRect(barRect, radius, radius, glow)
        }

        bar.shader = barShader
        bar.alpha = if (lit) 255 else 80
        canvas.drawRoundRect(barRect, radius, radius, bar)

        if (lit) {
            // Vệt sáng trắng chạy qua lại trên thanh.
            val band = (right - left) * 0.12f
            val x = left + phase * (right - left)
            highlight.shader = LinearGradient(
                x - band, 0f, x + band, 0f,
                intArrayOf(0x00FFFFFF, 0xCCFFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(barRect, radius, radius, highlight)
        }
    }
}
