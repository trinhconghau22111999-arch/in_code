package Com.hau.name

import android.content.Context

/** Cài đặt quét: giới hạn quét trùng, lọc ký tự đặc biệt, ô loại trừ. Lưu trong SharedPreferences. */
object ScanSettings {
    private const val PREFS = "scan_settings"
    private const val KEY_DUP = "dup_limit"
    private const val KEY_FILTER = "filter_special"
    private const val KEY_EXCLUDE = "exclude"
    const val DEFAULT_DUP_LIMIT = 2

    data class Values(val dupLimit: Int, val filterSpecial: Boolean, val exclude: String)

    fun get(ctx: Context): Values {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Values(
            dupLimit = p.getInt(KEY_DUP, DEFAULT_DUP_LIMIT).coerceIn(1, 99),
            filterSpecial = p.getBoolean(KEY_FILTER, true),
            exclude = p.getString(KEY_EXCLUDE, "") ?: ""
        )
    }

    fun save(ctx: Context, v: Values) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_DUP, v.dupLimit.coerceIn(1, 99))
            .putBoolean(KEY_FILTER, v.filterSpecial)
            .putString(KEY_EXCLUDE, v.exclude)
            .apply()
    }

    /**
     * Ký tự đặc biệt đầu tiên của mã. Chữ, số, khoảng trắng và các ký tự trong ô loại trừ
     * không bị coi là đặc biệt. Trả về null nếu mã hợp lệ hoặc đang tắt bộ lọc.
     */
    fun firstSpecialChar(code: String, v: Values): Char? {
        if (!v.filterSpecial) return null
        for (c in code) {
            if (c.isLetterOrDigit() || c.isWhitespace()) continue
            if (v.exclude.indexOf(c) >= 0) continue
            return c
        }
        return null
    }
}
