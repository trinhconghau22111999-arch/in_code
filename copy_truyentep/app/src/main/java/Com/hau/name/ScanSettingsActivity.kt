package Com.hau.name

import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Màn hình Cài đặt quét: giới hạn quét trùng, lọc ký tự đặc biệt, ô loại trừ, lịch sử, xuất Excel, xoá. */
class ScanSettingsActivity : AppCompatActivity() {

    private lateinit var inputDup: EditText
    private lateinit var checkFilter: CheckBox
    private lateinit var inputExclude: EditText
    private lateinit var textHistory: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scan_settings)
        inputDup = findViewById(R.id.input_dup)
        checkFilter = findViewById(R.id.check_filter)
        inputExclude = findViewById(R.id.input_exclude)
        textHistory = findViewById(R.id.text_history)

        val v = ScanSettings.get(this)
        inputDup.setText(v.dupLimit.toString())
        checkFilter.isChecked = v.filterSpecial
        inputExclude.setText(v.exclude)

        findViewById<Button>(R.id.btn_save).setOnClickListener { saveSettings() }
        findViewById<Button>(R.id.btn_export).setOnClickListener { exportExcel() }
        findViewById<Button>(R.id.btn_clear).setOnClickListener { confirmClear() }
        refreshHistory()
    }

    private fun saveSettings() {
        val dup = inputDup.text.toString().toIntOrNull()
        if (dup == null || dup < 1) {
            toast("Giới hạn quét trùng phải là số từ 1 trở lên")
            return
        }
        ScanSettings.save(this, ScanSettings.Values(
            dupLimit = dup,
            filterSpecial = checkFilter.isChecked,
            exclude = inputExclude.text.toString()
        ))
        toast("Đã lưu cài đặt")
    }

    private fun refreshHistory() {
        val n = ScanHistoryStore.load(this).size
        textHistory.text = "Lịch sử: $n mã (giữ tối đa 30 ngày)"
    }

    private fun exportExcel() {
        val entries = ScanHistoryStore.load(this)
        if (entries.isEmpty()) {
            toast("Chưa có lịch sử để xuất")
            return
        }
        val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())
        val rows = entries.map { listOf(it.code, fmt.format(Date(it.timeMs))) }
        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "lich_su_quet_${System.currentTimeMillis()}.xlsx")
        try {
            XlsxWriter.write(file, listOf("Mã", "Thời gian"), rows)
            toast("Đã xuất: ${file.absolutePath}")
        } catch (e: Exception) {
            toast("Không xuất được file Excel: ${e.message}")
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("Xoá lịch sử")
            .setMessage("Xoá toàn bộ lịch sử quét?")
            .setPositiveButton("Xoá") { _, _ ->
                ScanHistoryStore.clear(this)
                refreshHistory()
                toast("Đã xoá lịch sử")
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
