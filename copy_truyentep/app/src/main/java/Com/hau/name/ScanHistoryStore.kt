package Com.hau.name

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Lịch sử quét: lưu trong bộ nhớ app, tự xoá mục cũ hơn 30 ngày. */
object ScanHistoryStore {
    private const val FILE = "scan_history.json"
    private const val KEEP_MS = 30L * 24L * 3600L * 1000L

    data class Entry(val code: String, val timeMs: Long)

    fun load(ctx: Context): MutableList<Entry> {
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return mutableListOf()
        val arr = try { JSONArray(f.readText()) } catch (e: Exception) { JSONArray() }
        val cutoff = System.currentTimeMillis() - KEEP_MS
        val out = mutableListOf<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val t = o.getLong("t")
            if (t >= cutoff) out.add(Entry(o.getString("c"), t))
        }
        return out
    }

    @Synchronized
    fun append(ctx: Context, code: String) {
        val list = load(ctx)
        list.add(Entry(code, System.currentTimeMillis()))
        save(ctx, list)
    }

    fun save(ctx: Context, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("c", it.code).put("t", it.timeMs)) }
        File(ctx.filesDir, FILE).writeText(arr.toString())
    }

    fun clear(ctx: Context) {
        File(ctx.filesDir, FILE).delete()
    }
}
