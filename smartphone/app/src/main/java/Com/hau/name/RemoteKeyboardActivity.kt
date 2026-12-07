package Com.hau.name

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Bàn phím + chuột gửi sang máy tính (chức năng lấy từ DK TV, nối vào luồng của in_code).
 * - Phím: {"type":"text-edit","del":n,"ins":"..."} -> máy tính xoá n ký tự rồi gõ ins (Enter = ins "\n").
 * - Vuốt trên bàn phím: {"type":"mouse","action":"move","dx":..,"dy":..}
 * - Nút CHUỘT TRÁI / CHUỘT PHẢI: {"type":"mouse","action":"click","button":"left"|"right"}
 */
/** Một điểm của vệt sáng khi lướt chuột. */
private class TrailPoint(val x: Float, val y: Float, val t: Long)

class RemoteKeyboardActivity : AppCompatActivity() {

    companion object {
        private val BG = 0xFF0A0E1A.toInt()
        private val CYAN = 0xFF00E5FF.toInt()
        private val PINK = 0xFFFF2E88.toInt()
        private val TEAL = 0xFF00897B.toInt()
        private val TEAL_DOWN = 0xFF00C9A7.toInt()
        private val TEXT = 0xFFFFFFFF.toInt()
        private val DIM = 0xFF8A93A6.toInt()
        private val MOUSE_LEFT_FILL = 0xFF1565C0.toInt()   // xanh dương: chuột trái
        private val MOUSE_RIGHT_FILL = 0xFFAD1457.toInt()  // hồng đậm: chuột phải
        private const val MOUSE_SENS = 1.6f
        private const val TRAIL_MS = 350L   // vệt sáng mờ dần trong 350 ms
        private val MIC_FILL = 0xFF6A1B9A.toInt()     // tím: nút mic
        private val MIC_STROKE = 0xFFCE93D8.toInt()
        @Volatile var vnMode = true
    }

    private val io = Executors.newSingleThreadExecutor()
    private lateinit var feedback: ScanFeedback
    private val ui = Handler(Looper.getMainLooper())

    // ---- Mic: nhận dạng giọng nói (cách làm như bàn phím key: SpeechRecognizer + khung Huỷ/Nhập/Gửi)
    private var speech: SpeechRecognizer? = null
    private var micOpen = false
    private var micRecognized = ""
    private lateinit var micPanel: LinearLayout
    private lateinit var micStatus: TextView
    private val micPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startMicListening()
        else Toast.makeText(this, "Cần cấp quyền micro để dùng giọng nói", Toast.LENGTH_SHORT).show()
    }

    private val raw = StringBuilder()
    private var shown = 0
    private var shift = false
    private var symbols = false
    private val echo = StringBuilder()
    private lateinit var echoTv: TextView
    private lateinit var keys: LinearLayout

    private var pendDx = 0f
    private var pendDy = 0f
    private var moveQueued = false
    private var pendScroll = 0f
    private var scrollQueued = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- gửi sang máy tính

    private fun send(o: JSONObject) {
        val s = o.toString()
        io.execute { CameraStreamService.instance?.sendJson(s) }
    }

    private fun sendText(del: Int, ins: String) {
        if (del <= 0 && ins.isEmpty()) return
        send(JSONObject().put("type", "text-edit").put("del", del).put("ins", ins))
    }

    private fun sendClick(button: String) {
        send(JSONObject().put("type", "mouse").put("action", "click").put("button", button))
    }

    private fun queueMove(dx: Float, dy: Float) {
        pendDx += dx
        pendDy += dy
        if (!moveQueued) {
            moveQueued = true
            ui.postDelayed(flushMove, 16)
        }
    }

    private fun queueScroll(dy: Float) {
        pendScroll += dy
        if (!scrollQueued) {
            scrollQueued = true
            ui.postDelayed(flushScroll, 16)
        }
    }

    private val flushScroll = Runnable {
        scrollQueued = false
        val iy = pendScroll.roundToInt()
        pendScroll -= iy
        if (iy != 0) {
            send(JSONObject().put("type", "mouse").put("action", "scroll").put("dy", iy))
        }
    }

    // Gom các điểm vuốt trong 16 ms thành 1 tin để không gửi quá dày; phần lẻ được giữ lại cho lần sau.
    private val flushMove = Runnable {
        moveQueued = false
        val ix = pendDx.roundToInt()
        val iy = pendDy.roundToInt()
        pendDx -= ix
        pendDy -= iy
        if (ix != 0 || iy != 0) {
            send(JSONObject().put("type", "mouse").put("action", "move").put("dx", ix).put("dy", iy))
        }
    }

    // ---------------------------------------------------------------- gõ

    private fun emit(del: Int, ins: String) {
        if (del > 0) echo.setLength((echo.length - del).coerceAtLeast(0))
        echo.append(ins)
        if (echo.length > 400) echo.delete(0, echo.length - 200)
        echoTv.text = echo.toString().takeLast(120)
        sendText(del, ins)
    }

    private fun resetWord() {
        raw.setLength(0)
        shown = 0
    }

    private fun typeLetter(ch: Char) {
        val c = if (shift) Character.toUpperCase(ch) else ch
        if (shift) {
            shift = false
            rebuild()
        }
        if (!vnMode) {
            emit(0, c.toString())
            return
        }
        raw.append(c)
        val out = Telex.compose(raw.toString())
        emit(shown, out)
        shown = out.length
    }

    private fun typeOther(s: String) {
        resetWord()
        emit(0, s)
    }

    private fun backspace() {
        if (vnMode && raw.isNotEmpty()) {
            raw.setLength(raw.length - 1)
            val out = Telex.compose(raw.toString())
            emit(shown, out)
            shown = out.length
        } else {
            resetWord()
            emit(1, "")
        }
    }

    private fun doEnter() {
        resetWord()
        echo.setLength(0)
        echoTv.text = ""
        sendText(0, "\n")
    }

    // ---------------------------------------------------------------- giao diện

    private fun rect(fill: Int, stroke: Int) = GradientDrawable().apply {
        cornerRadius = dp(8).toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }

    private fun keyBg(base: Int) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), rect(TEAL_DOWN, CYAN))
        addState(intArrayOf(), rect(base, 0xFF26A69A.toInt()))
    }

    private fun key(label: String, weight: Float, base: Int = TEAL, sp: Float = 22f, click: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = sp
            setTextColor(TEXT)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = keyBg(base)
            setOnClickListener {
                feedback.onKeyPress()
                click()
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight)
                .also { it.setMargins(dp(2), dp(2), dp(2), dp(2)) }
        }

    private fun spacer(weight: Float) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight)
    }

    private fun row(vararg items: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        items.forEach { addView(it) }
        layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
    }

    private fun bsKey(weight: Float): TextView {
        val bs = key("⌫", weight, TEAL, 30f) { }
        val repeat = object : Runnable {
            override fun run() {
                feedback.onKeyPress()
                backspace()
                ui.postDelayed(this, 70)
            }
        }
        bs.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    feedback.onKeyPress()
                    backspace()
                    ui.postDelayed(repeat, 400)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    ui.removeCallbacks(repeat)
                }
            }
            true
        }
        return bs
    }

    private fun chars(s: String): Array<View> = s.map { c ->
        if (symbols) key(c.toString(), 1f) { typeOther(c.toString()) }
        else key((if (shift) Character.toUpperCase(c) else c).toString(), 1f) { typeLetter(c) }
    }.toTypedArray()

    private fun rebuild() {
        keys.removeAllViews()
        keys.addView(row(*"1234567890".map { d -> key(d.toString(), 1f) { typeOther(d.toString()) } }.toTypedArray()))
        if (!symbols) {
            keys.addView(row(*chars("qwertyuiop")))
            keys.addView(row(spacer(0.5f), *chars("asdfghjkl"), spacer(0.5f)))
            val shiftKey = key("⇧", 1.5f, if (shift) 0xFF7C4DFF.toInt() else TEAL, 30f) {
                shift = !shift
                rebuild()
            }
            keys.addView(row(shiftKey, *chars("zxcvbnm"), bsKey(1.5f)))
        } else {
            keys.addView(row(*chars("@#\$%&*-+()")))
            keys.addView(row(*chars("!\"':;/_=[]")))
            keys.addView(row(spacer(1.5f), *chars("~^<>{}|\\"), bsKey(1.5f)))
        }
        keys.addView(row(
            key(if (symbols) "ABC" else "?123", 1.5f, TEAL, 18f) { symbols = !symbols; resetWord(); rebuild() },
            key(if (vnMode) "VN" else "EN", 1.2f, TEAL, 18f) { vnMode = !vnMode; resetWord(); rebuild() },
            key(",", 1f) { typeOther(",") },
            key(if (vnMode) "Tiếng Việt" else "English", 4f, TEAL, 16f) { typeOther(" ") },
            key(".", 1f) { typeOther(".") },
            key("?", 1f) { typeOther("?") },
            key("↵", 1.8f, TEAL, 30f) { doEnter() }
        ))
    }

    // ---------------------------------------------------------------- mic (giọng nói)

    /** Bấm MIC: xin quyền micro nếu chưa có, rồi bắt đầu nghe. */
    private fun onMicTap() {
        if (micOpen) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Máy không hỗ trợ nhận dạng giọng nói.", Toast.LENGTH_SHORT).show()
            return
        }
        startMicListening()
    }

    private fun startMicListening() {
        if (micOpen) return
        micOpen = true
        micRecognized = ""
        micStatus.text = "Đang nghe..."
        keys.visibility = View.GONE
        micPanel.visibility = View.VISIBLE
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (vnMode) "vi-VN" else "en-US")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        speech?.destroy()
        speech = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!t.isNullOrBlank()) {
                        micRecognized = t
                        micStatus.text = t
                    }
                }
                override fun onError(error: Int) { closeMic() }
                override fun onPartialResults(partialResults: Bundle?) {
                    val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!t.isNullOrBlank()) {
                        micStatus.text = t
                        micRecognized = t
                    }
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startListening(intent)
        }
    }

    private fun closeMic() {
        speech?.stopListening()
        speech?.destroy()
        speech = null
        micOpen = false
        micRecognized = ""
        micPanel.visibility = View.GONE
        keys.visibility = View.VISIBLE
    }

    /** Nhập: gửi chữ rồi thêm 1 dấu cách để gõ tiếp. Gửi: gửi chữ rồi bấm Enter. Không có chữ thì không gửi. */
    private fun sendMicText(pressEnter: Boolean) {
        val text = micRecognized.trim()
        if (text.isNotEmpty()) {
            resetWord()
            if (pressEnter) {
                emit(0, text)
                doEnter()
            } else {
                emit(0, "$text ")
            }
        }
        closeMic()
    }

    private fun micActionButton(label: String, first: Boolean, click: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(TEXT)
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(10), dp(8), dp(10))
        background = rect(0x552A1F4A, 0xFFCE93D8.toInt())
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
            if (!first) it.marginStart = dp(10)
        }
    }

    /** Khung ghi âm: thay chỗ bàn phím khi đang nghe; chữ đang nhận dạng ở trên, 3 nút Huỷ / Nhập / Gửi ở dưới. */
    private fun buildMicPanel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setBackgroundColor(0xFF1A0F2E.toInt())
        visibility = View.GONE
        micStatus = TextView(this@RemoteKeyboardActivity).apply {
            text = "Đang nghe..."
            setTextColor(TEXT)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        addView(micStatus, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(LinearLayout(this@RemoteKeyboardActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(micActionButton("Huỷ", first = true) { closeMic() })
            addView(micActionButton("Nhập", first = false) { sendMicText(pressEnter = false) })
            addView(micActionButton("Gửi", first = false) { sendMicText(pressEnter = true) })
        }, LinearLayout.LayoutParams(-1, -2).also { it.setMargins(dp(16), 0, dp(16), dp(12)) })
    }

    // Mỗi nút chuột có nền riêng (khác bàn phím và khác nhau) để nhận biết nhanh
    private fun barButton(label: String, fill: Int, stroke: Int, click: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 11f
        setTextColor(TEXT)
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = rect(fill, stroke)
        setOnClickListener { click() }
        // Kích cỡ: ngang gấp 3, cao gấp 3/2 so với kích cỡ tự nhiên hiện tại của nút
        measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        layoutParams = LinearLayout.LayoutParams(measuredWidth * 3, measuredHeight * 3 / 2)
            .also { it.marginStart = dp(6) }
    }

    private fun buildTopBar(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(barButton("CHUỘT TRÁI", MOUSE_LEFT_FILL, CYAN) {
            feedback.onKeyPress()
            sendClick("left")
        })
        // Giữa hàng: tiêu đề, bên dưới là chữ đang gõ
        val center = LinearLayout(this@RemoteKeyboardActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(TextView(this@RemoteKeyboardActivity).apply {
                text = "GÕ SANG MÁY TÍNH"
                textSize = 10f
                setTextColor(DIM)
                letterSpacing = 0.18f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            }, LinearLayout.LayoutParams(-1, -2))
            echoTv = TextView(this@RemoteKeyboardActivity).apply {
                textSize = 15f
                setTextColor(CYAN)
                isSingleLine = true
                gravity = Gravity.CENTER
                ellipsize = TextUtils.TruncateAt.START
                setPadding(dp(8), 0, dp(8), 0)
            }
            addView(echoTv, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(8) })
        }
        addView(center, LinearLayout.LayoutParams(0, -2, 1f))
        addView(barButton("🎤 MIC", MIC_FILL, MIC_STROKE) { onMicTap() })
        addView(barButton("CHUỘT PHẢI", MOUSE_RIGHT_FILL, PINK) {
            feedback.onKeyPress()
            sendClick("right")
        })
    }

    /** Vùng bàn phím: chạm nhẹ = gõ phím; vuốt 1 ngón = di chuyển chuột; vuốt 2 ngón = cuộn trang.
     *  Phím đang chạm bị huỷ khi bắt đầu vuốt, nên không gõ nhầm. Hiệu ứng: viền sáng khi lướt/cuộn,
     *  vệt sáng mờ dần theo ngón tay khi di chuyển chuột. */
    private inner class SwipeLayout(ctx: Context) : LinearLayout(ctx) {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop * 1.5f
        private var x0 = 0f
        private var y0 = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var lastAvgY = 0f
        private var swiping = false        // 1 ngón: di chuyển chuột
        private var scrolling = false      // 2 ngón: cuộn
        private var ignoreUntilUp = false  // vừa nhấc bớt ngón: chờ nhả hết mới nhận cử chỉ mới

        private val trail = ArrayDeque<TrailPoint>()
        private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYAN; style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = CYAN
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private val rect = RectF()

        init { setWillNotDraw(false) }

        private fun addTrail(x: Float, y: Float) {
            trail.addLast(TrailPoint(x, y, SystemClock.uptimeMillis()))
            while (trail.size > 40) trail.removeFirst()
            invalidate()
        }

        private fun avgY(e: MotionEvent): Float {
            var sum = 0f
            for (i in 0 until e.pointerCount) sum += e.getY(i)
            return sum / e.pointerCount
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.x; y0 = e.y; lastX = e.x; lastY = e.y
                    swiping = false; scrolling = false; ignoreUntilUp = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2 && !ignoreUntilUp) {
                    swiping = false
                    scrolling = true
                    lastAvgY = avgY(e)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> if (!swiping && !scrolling && !ignoreUntilUp && e.pointerCount == 1 &&
                    (abs(e.x - x0) > slop || abs(e.y - y0) > slop)) {
                    swiping = true
                    lastX = e.x; lastY = e.y
                    addTrail(e.x, e.y)
                    return true
                }
            }
            return false
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2 && !ignoreUntilUp) {
                    swiping = false
                    scrolling = true
                    lastAvgY = avgY(e)
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (scrolling) {
                        val avg = avgY(e)
                        queueScroll(avg - lastAvgY)
                        lastAvgY = avg
                        invalidate()
                    } else if (swiping) {
                        queueMove((e.x - lastX) * MOUSE_SENS, (e.y - lastY) * MOUSE_SENS)
                        lastX = e.x; lastY = e.y
                        addTrail(e.x, e.y)
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> if (e.pointerCount <= 2) {
                    // Còn 1 ngón: dừng cuộn và chờ nhả hết, không tự chuyển sang di chuyển chuột
                    scrolling = false
                    ignoreUntilUp = true
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    swiping = false
                    scrolling = false
                    ignoreUntilUp = false
                    invalidate()
                }
            }
            return if (swiping || scrolling) true else super.onTouchEvent(e)
        }

        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            val now = SystemClock.uptimeMillis()
            while (trail.isNotEmpty() && now - trail.first().t > TRAIL_MS) trail.removeFirst()
            if (swiping || scrolling) {
                borderPaint.alpha = 180
                rect.set(dp(2).toFloat(), dp(2).toFloat(), width - dp(2).toFloat(), height - dp(2).toFloat())
                c.drawRoundRect(rect, dp(12).toFloat(), dp(12).toFloat(), borderPaint)
            }
            for (p in trail) {
                val age = (now - p.t).toFloat() / TRAIL_MS
                trailPaint.alpha = ((1f - age) * 200).toInt().coerceIn(0, 255)
                c.drawCircle(p.x, p.y, dp(14) * (1f - 0.5f * age), trailPaint)
            }
            if (trail.isNotEmpty()) postInvalidateOnAnimation()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        feedback = ScanFeedback(this)
        micPanel = buildMicPanel()
        window.statusBarColor = BG
        window.navigationBarColor = BG
        keys = SwipeLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), 0, dp(4), dp(4))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(8), 0, dp(8), dp(6))   // sát mép trên: nút chuột nằm cận thanh trạng thái
            addView(buildTopBar(), LinearLayout.LayoutParams(-1, -2))
            addView(keys, LinearLayout.LayoutParams(-1, 0, 1f).also { it.topMargin = dp(10) })   // cách hàng nút chuột một chút
            addView(micPanel, LinearLayout.LayoutParams(-1, 0, 1f).also { it.topMargin = dp(10) })
        }
        setContentView(root)
        rebuild()
    }

    override fun onDestroy() {
        io.shutdown()
        ui.removeCallbacksAndMessages(null)
        speech?.destroy()
        feedback.release()
        super.onDestroy()
    }
}
