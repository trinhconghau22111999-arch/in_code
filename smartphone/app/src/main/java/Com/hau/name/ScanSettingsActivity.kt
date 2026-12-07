package Com.hau.name

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File

/**
 * Man hinh CAI DAT cua khung quet (mo bang nut "Cài đặt" tren khung quet). Chuc nang copy tu
 * app ban phim "key":
 *  - Gioi han quet trung lap (mac dinh 2)
 *  - Bo loc ky tu dac biet + cac o loai tru
 *  - Lich su quet: so muc, tu dong xoa (tat / moi ngay / 2 ngay 1 lan), xuat Excel & chia se, xoa lich su
 */
class ScanSettingsActivity : AppCompatActivity() {

    private var updateStatus: android.widget.TextView? = null

    private lateinit var limitValue: TextView
    private lateinit var toggleBox: TextView
    private lateinit var exceptionsBox: LinearLayout
    private lateinit var historyCount: TextView
    private lateinit var autoClearRow: LinearLayout
    private lateinit var photoToggle: TextView
    private lateinit var captureBtnToggle: TextView
    private lateinit var zoomRow: LinearLayout
    private lateinit var feedback: ScanFeedback

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        feedback = ScanFeedback(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(BG)
            addView(root)
        })

        // ---------- Gioi han quet trung lap ----------
        root.addView(heading("Giới hạn quét trùng lặp"))
        root.addView(body(
            "Khi quét liên tục cùng 1 mã QR/mã vạch nhiều lần liền nhau, chỉ xuất dữ liệu tối đa " +
                "số lần đặt dưới đây rồi tự dừng (quét mã KHÁC thì đếm lại từ đầu). " +
                "Khi bật chụp ảnh, số này là số lần xuất dữ liệu (mỗi lần xuất cần đọc mã 2 lần)."
        ))
        root.addView(stepperRow(), lpWrap(top = 8))

        // ---------- Bo loc ky tu dac biet ----------
        root.addView(heading("Bộ lọc ký tự đặc biệt"))
        toggleBox = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = box(CARD, 12, ACCENT)
            setOnClickListener {
                ScanFilterSettings.setBlockSpecialEnabled(
                    this@ScanSettingsActivity, !ScanFilterSettings.isBlockSpecialEnabled(this@ScanSettingsActivity)
                )
                refreshToggle()
            }
        }
        root.addView(toggleBox, lpWrap(top = 8))
        root.addView(body(
            "Ký tự đặc biệt = mọi ký tự không phải chữ cái, chữ số hay khoảng trắng " +
                "(ví dụ: - _ . / @ # % ...). Mã có ký tự đặc biệt sẽ không được xuất vào ô nhập " +
                "và không lưu vào lịch sử."
        ))
        root.addView(body(
            "Ngoại trừ: các ký tự nhập vào ô bên dưới KHÔNG bị coi là đặc biệt (mã chứa chúng vẫn " +
                "được xuất). Gõ liền nhau, ví dụ: -_./   Bấm \"+\" để thêm ô loại trừ."
        ))
        exceptionsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(exceptionsBox)
        root.addView(actionButton("+   THÊM Ô LOẠI TRỪ", light = true) {
            ScanFilterSettings.addExceptionField(this)
            rebuildExceptions()
        }, lpWrap(top = 8))

        // ---------- Cap nhat ung dung ----------
        root.addView(heading("Cập nhật ứng dụng"))
        updateStatus = android.widget.TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            text = "Bấm nút bên dưới để kiểm tra bản mới nhất."
        }
        root.addView(updateStatus, lpWrap(top = 8))
        root.addView(actionButton("KIỂM TRA VÀ CẬP NHẬT", light = false) { updateFlow() }, lpWrap(top = 8))

        // ---------- Nut Chup tren man quet (mac dinh an) ----------
        root.addView(heading("Nút Chụp trên màn quét"))
        captureBtnToggle = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = box(CARD, 12, ACCENT)
            setOnClickListener {
                CaptureButtonSettings.setVisible(this@ScanSettingsActivity, !CaptureButtonSettings.isVisible(this@ScanSettingsActivity))
                refreshCaptureBtn()
            }
        }
        root.addView(captureBtnToggle, lpWrap(top = 8))
        root.addView(body("Mặc định ẩn. Bật để hiện nút Chụp: bấm Chụp để hiện khung, bấm Chụp lần nữa để đọc chữ trong khung và dán mã vào ô tìm."))

        // ---------- Chup anh khi quet ----------
        root.addView(heading("Chụp ảnh khi quét"))
        photoToggle = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = box(CARD, 12, ACCENT)
            setOnClickListener {
                val on = !ScanPhotoSettings.isEnabled(this@ScanSettingsActivity)
                ScanPhotoSettings.setEnabled(this@ScanSettingsActivity, on)
                if (on && !ScanPhotoSaver.hasStoragePermission(this@ScanSettingsActivity)) {
                    androidx.core.app.ActivityCompat.requestPermissions(
                        this@ScanSettingsActivity,
                        arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 3001
                    )
                }
                refreshPhoto()
            }
        }
        root.addView(photoToggle, lpWrap(top = 8))
        root.addView(body(
            "Mỗi mã được đọc 2 lần: lần 1 app chụp ảnh gốc (không phóng to) và chưa xuất dữ liệu, " +
                "lần 2 phải trùng mã lần 1 mới xuất (không chụp thêm). Ảnh lưu vào thư viện ảnh, " +
                "thư mục Pictures/MayQuet/, tên ảnh = mã + ngày giờ, trên ảnh có in mã và thời gian."
        ))
        root.addView(body("Phóng to khi quét (đưa máy xa hơn vẫn đọc được mã; ảnh chụp vẫn là ảnh gốc):"))
        zoomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(zoomRow)

        // ---------- Rung & tieng bip khi quet thanh cong ----------
        root.addView(heading("Rung khi quét thành công"))
        root.addView(body("Kéo thanh sang phải để rung mạnh hơn, sang trái để rung nhẹ hơn. Kéo hết về 0 = không rung. Rung ngay khi đọc được mã (không chờ gửi sang máy tính)."))
        root.addView(levelSlider(
            { ScanFeedback.getVibrateLevel(this) },
            { ScanFeedback.setVibrateLevel(this, it) },
            { feedback.previewVibrate(it) }
        ), lpWrap(top = 8))

        root.addView(heading("Tiếng bíp khi quét thành công"))
        root.addView(body("Kéo thanh sang phải để bíp to hơn, sang trái để nhỏ hơn. Kéo hết về 0 = không kêu. Âm lượng bíp còn phụ thuộc âm lượng đa phương tiện (media) của điện thoại."))
        root.addView(levelSlider(
            { ScanFeedback.getBeepLevel(this) },
            { ScanFeedback.setBeepLevel(this, it) },
            { feedback.previewBeep(it) }
        ), lpWrap(top = 8))

        // ---------- Lich su quet ----------
        root.addView(heading("Lịch sử quét"))
        historyCount = body("")
        root.addView(historyCount)
        root.addView(body("Tự động xoá toàn bộ lịch sử:"))
        autoClearRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(autoClearRow)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(
            actionButton("XUẤT EXCEL & CHIA SẺ", light = false) { exportAndShare() },
            LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(8) }
        )
        actions.addView(
            actionButton("XOÁ LỊCH SỬ", light = false) {
                ScanHistoryStore.clearEntries(this)
                refreshHistoryCount()
                toast("Đã xoá lịch sử quét")
            },
            LinearLayout.LayoutParams(0, dp(52), 1f)
        )
        root.addView(actions, lpWrap(top = 12))

        refreshAll()
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
    }

    override fun onDestroy() {
        feedback.release()
        super.onDestroy()
    }

    private fun refreshAll() {
        refreshLimit()
        refreshToggle()
        rebuildExceptions()
        refreshAutoClear()
        refreshHistoryCount()
        refreshPhoto()
        refreshCaptureBtn()
    }

    private fun refreshCaptureBtn() {
        val on = CaptureButtonSettings.isVisible(this)
        captureBtnToggle.text = (if (on) "✅  " else "⬜  ") + "Hiện nút Chụp"
    }

    private fun refreshPhoto() {
        val on = ScanPhotoSettings.isEnabled(this)
        photoToggle.text = (if (on) "✅  " else "⬜  ") + "Chụp ảnh mỗi khi quét được mã"
        zoomRow.removeAllViews()
        val current = ScanPhotoSettings.getZoom(this)
        ScanPhotoSettings.ZOOM_CHOICES.forEach { z ->
            val label = if (z % 1f == 0f) "${z.toInt()}x" else "${z}x"
            val chip = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 14f
                setTextColor(Color.WHITE)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = box(if (current == z) ACCENT else CHIP, 20)
                setOnClickListener {
                    ScanPhotoSettings.setZoom(this@ScanSettingsActivity, z)
                    refreshPhoto()
                }
            }
            zoomRow.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8); topMargin = dp(6) })
        }
    }

    // ============================== GIOI HAN TRUNG LAP ==============================

    private fun stepperRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(squareButton("−") {
            ScanHistoryStore.setDuplicateLimit(this, ScanHistoryStore.getDuplicateLimit(this) - 1)
            refreshLimit()
        }, LinearLayout.LayoutParams(dp(64), dp(56)))
        limitValue = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 22f
            setTextColor(Color.WHITE)
        }
        row.addView(limitValue, LinearLayout.LayoutParams(dp(72), dp(56)))
        row.addView(squareButton("+") {
            ScanHistoryStore.setDuplicateLimit(this, ScanHistoryStore.getDuplicateLimit(this) + 1)
            refreshLimit()
        }, LinearLayout.LayoutParams(dp(64), dp(56)))
        return row
    }

    private fun refreshLimit() {
        limitValue.text = ScanHistoryStore.getDuplicateLimit(this).toString()
    }

    // ============================== BO LOC KY TU DAC BIET ==============================

    private fun refreshToggle() {
        val on = ScanFilterSettings.isBlockSpecialEnabled(this)
        toggleBox.text = (if (on) "✅  " else "⬜  ") + "Không xuất kết quả khi mã quét có ký tự đặc biệt"
    }

    private fun rebuildExceptions() {
        exceptionsBox.removeAllViews()
        ScanFilterSettings.getExceptionFields(this).forEachIndexed { index, value ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val edit = EditText(this).apply {
                setText(value)
                hint = "Ngoại trừ (vd: -_./)"
                setHintTextColor(Color.parseColor("#8A7FA3"))
                setTextColor(Color.WHITE)
                textSize = 18f
                setSingleLine(true)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        ScanFilterSettings.setExceptionField(this@ScanSettingsActivity, index, s?.toString() ?: "")
                    }
                })
            }
            row.addView(edit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(squareButton("✕") {
                ScanFilterSettings.removeExceptionField(this, index)
                rebuildExceptions()
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
            exceptionsBox.addView(row, lpWrap(top = 8))
        }
    }

    // ============================== LICH SU QUET ==============================

    private fun refreshAutoClear() {
        autoClearRow.removeAllViews()
        val current = ScanHistoryStore.getAutoClearDays(this)
        listOf(
            "Tắt" to ScanHistoryStore.AUTO_CLEAR_OFF,
            "Mỗi ngày" to ScanHistoryStore.AUTO_CLEAR_EVERY_DAY,
            "2 ngày 1 lần" to ScanHistoryStore.AUTO_CLEAR_EVERY_2_DAYS
        ).forEach { (label, days) ->
            val chip = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 14f
                setTextColor(Color.WHITE)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = box(if (current == days) ACCENT else CHIP, 20)
                setOnClickListener {
                    ScanHistoryStore.setAutoClearDays(this@ScanSettingsActivity, days)
                    refreshAutoClear()
                }
            }
            autoClearRow.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8); topMargin = dp(6) })
        }
    }

    private fun refreshHistoryCount() {
        val count = ScanHistoryStore.getEntries(this).size
        historyCount.text = "$count mục đã lưu (không giới hạn số lượng mỗi ngày)."
    }

    /** Xuat toan bo lich su ra file .xlsx (2 cot: Noi dung, Thoi gian) roi chia se. */
    private fun exportAndShare() {
        val entries = ScanHistoryStore.getEntries(this)
        if (entries.isEmpty()) {
            toast("Chưa có lịch sử để xuất.")
            return
        }
        try {
            val exportDir = File(cacheDir, "exports").apply { mkdirs() }
            val file = File(exportDir, "lich_su_quet.xlsx")
            val rows = entries.map { listOf(it.content, ScanHistoryStore.formatTimestamp(it.timestampMs)) }
            XlsxExporter.writeXlsx(file, listOf("Nội dung", "Thời gian"), rows)

            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(share, "Chia sẻ file lịch sử quét"))
        } catch (e: Exception) {
            toast("Không xuất được file: ${e.message}")
        }
    }

    /** Thanh keo ngang 0..100 (0 = tat). Tha tay ra thi chay thu (rung/bip) o muc vua chon. */
    private fun levelSlider(get: () -> Int, set: (Int) -> Unit, preview: (Int) -> Unit): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val label = TextView(this).apply { textSize = 16f; setTextColor(Color.WHITE) }
        fun show(level: Int) { label.text = if (level <= 0) "Tắt" else "$level%" }
        val bar = SeekBar(this).apply {
            max = 100
            progress = get()
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                    show(value)
                    if (fromUser) set(value)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) { preview(sb?.progress ?: 0) }
            })
        }
        show(bar.progress)
        box.addView(label)
        box.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        return box
    }

    // ============================== HELPER GIAO DIEN ==============================

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** Kiểm tra bản mới trên Release, tải APK rồi mở trình cài đặt. Mạng chạy ngoài luồng chính. */
    private fun updateFlow() {
        val status = updateStatus ?: return
        status.text = "Đang kiểm tra..."
        Thread {
            try {
                val st = UpdateChecker.check(applicationContext)
                if (!st.hasUpdate) {
                    runOnUiThread { status.text = "Đang dùng bản mới nhất (${st.current})" }
                    return@Thread
                }
                val apkUrl = st.apkUrl ?: return@Thread
                runOnUiThread { status.text = "Có bản mới ${st.latest} (đang dùng ${st.current}). Đang tải..." }
                val file = UpdateChecker.download(applicationContext, apkUrl)
                runOnUiThread {
                    status.text = "Đã tải xong. Mở trình cài đặt..."
                    UpdateChecker.install(applicationContext, file)
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Cập nhật lỗi: ${e.message}" }
            }
        }.start()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun lpWrap(top: Int = 0) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun box(fill: Int, radiusDp: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(2), stroke)
    }

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        setTextColor(Color.WHITE)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        layoutParams = lpWrap(top = 22)
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(MUTED)
        layoutParams = lpWrap(top = 6)
    }

    private fun squareButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 22f
        setTextColor(Color.WHITE)
        background = box(CARD, 10, ACCENT)
        setOnClickListener { onClick() }
    }

    private fun actionButton(label: String, light: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 14f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(if (light) DARK_TEXT else Color.WHITE)
        background = box(if (light) LIGHT_BTN else CARD, 8, if (light) null else ACCENT)
        setPadding(dp(12), dp(14), dp(12), dp(14))
        setOnClickListener { onClick() }
    }

    companion object {
        private val BG = Color.parseColor("#1B0F2E")
        private val CARD = Color.parseColor("#2A1D45")
        private val CHIP = Color.parseColor("#3E3257")
        private val ACCENT = Color.parseColor("#E57C73")
        private val MUTED = Color.parseColor("#C9C2D9")
        private val LIGHT_BTN = Color.parseColor("#D6D6D6")
        private val DARK_TEXT = Color.parseColor("#1B0F2E")
    }
}
