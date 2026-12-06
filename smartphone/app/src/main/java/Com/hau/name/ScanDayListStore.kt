package Com.hau.name

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.Calendar

/**
 * Danh sach ma tren man hinh chinh, luu trong FILE de khong mat khi thoat app.
 * Chi giu cac muc cua NGAY HOM NAY: qua 0h (nua dem) thi cac muc cua ngay truoc tu bi bo.
 * Moi muc: id (= thoi diem, ms), noi dung ma, duong dan anh (neu co chup).
 */
object ScanDayListStore {

    data class Row(val id: Long, val content: String, val photo: String?)

    private const val FILE_NAME = "scan_day_list.jsonl"
    private val lock = Any()

    /** 0h hom nay (gio may). */
    fun startOfToday(now: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        return c.timeInMillis
    }

    /** Thoi diem 0h ngay mai (gio may). */
    fun startOfTomorrow(now: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance().apply { timeInMillis = startOfToday(now); add(Calendar.DAY_OF_YEAR, 1) }
        return c.timeInMillis
    }

    /** Moi nhat dung dau. Muc cua ngay truoc bi loai (va file duoc ghi lai gon). */
    fun load(c: Context): List<Row> = synchronized(lock) { loadLocked(c) }

    fun add(c: Context, row: Row) = synchronized(lock) {
        val rows = loadLocked(c).toMutableList() // moi nhat truoc
        rows.add(0, row)
        writeLocked(c, rows)
    }

    fun setPhoto(c: Context, id: Long, photo: String) = synchronized(lock) {
        val rows = loadLocked(c).map { if (it.id == id) it.copy(photo = photo) else it }
        writeLocked(c, rows)
    }

    private fun file(c: Context) = File(c.applicationContext.filesDir, FILE_NAME)

    private fun loadLocked(c: Context): List<Row> {
        val f = file(c)
        if (!f.exists()) return emptyList()
        val since = startOfToday()
        val all = ArrayList<Row>()
        try {
            f.forEachLine(Charsets.UTF_8) { line ->
                if (line.isBlank()) return@forEachLine
                try {
                    val o = JSONObject(line)
                    all.add(Row(o.getLong("id"), o.getString("content"), if (o.has("photo")) o.getString("photo") else null))
                } catch (ignored: Exception) { }
            }
        } catch (ignored: Exception) { }
        val today = all.filter { it.id >= since }
        if (today.size != all.size) writeLocked(c, today.asReversed())
        return today.asReversed()
    }

    /** [rows] moi nhat truoc; file luu cu nhat truoc. */
    private fun writeLocked(c: Context, rows: List<Row>) {
        try {
            val sb = StringBuilder()
            for (r in rows.asReversed()) {
                val o = JSONObject().put("id", r.id).put("content", r.content)
                if (r.photo != null) o.put("photo", r.photo)
                sb.append(o.toString()).append('\n')
            }
            val f = file(c)
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(sb.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) { f.writeText(sb.toString(), Charsets.UTF_8); tmp.delete() }
        } catch (ignored: Exception) { }
    }
}
