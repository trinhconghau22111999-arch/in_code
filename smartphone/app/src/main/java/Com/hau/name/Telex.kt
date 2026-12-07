package Com.hau.name

/** Bộ gõ tiếng Việt kiểu Telex: ghép các phím đã gõ của TỪ đang gõ thành chữ có dấu. */
object Telex {
    private val TONES = mapOf(
        'a' to "aáàảãạ", 'ă' to "ăắằẳẵặ", 'â' to "âấầẩẫậ", 'e' to "eéèẻẽẹ", 'ê' to "êếềểễệ",
        'i' to "iíìỉĩị", 'o' to "oóòỏõọ", 'ô' to "ôốồổỗộ", 'ơ' to "ơớờởỡợ", 'u' to "uúùủũụ",
        'ư' to "ưứừửữự", 'y' to "yýỳỷỹỵ")
    private const val MODS = "ăâêôơư"

    fun compose(raw: String): String {
        val buf = ArrayList<Char>()
        val caps = ArrayList<Boolean>()
        var tone = 0
        for (ch in raw) {
            val up = Character.isUpperCase(ch)
            val c = Character.toLowerCase(ch)
            val n = buf.size
            val last: Char = if (n == 0) '\u0000' else buf[n - 1]
            val hasV = buf.any { TONES.containsKey(it) }
            val t = when (c) { 's' -> 1; 'f' -> 2; 'r' -> 3; 'x' -> 4; 'j' -> 5; else -> 0 }
            if (t != 0 && hasV) {
                if (tone == t) { tone = 0; buf.add(c); caps.add(up) } else tone = t
                continue
            }
            if (c == 'z' && tone != 0) { tone = 0; continue }
            if (c == 'd' && last == 'd') { buf[n - 1] = 'đ'; continue }
            if ((c == 'a' || c == 'e' || c == 'o') && last == c) {
                buf[n - 1] = when (c) { 'a' -> 'â'; 'e' -> 'ê'; else -> 'ô' }
                continue
            }
            if (c == 'w') {
                if (last == 'a') { buf[n - 1] = 'ă'; continue }
                if (last == 'o') {
                    if (n >= 2 && (buf[n - 2] == 'u' || buf[n - 2] == 'ư')) buf[n - 2] = 'ư'
                    buf[n - 1] = 'ơ'; continue
                }
                if (last == 'u') { buf[n - 1] = 'ư'; continue }
                buf.add('ư'); caps.add(up); continue
            }
            buf.add(c); caps.add(up)
        }
        if (tone != 0) {
            var idx = ArrayList<Int>()
            for (i in buf.indices) if (TONES.containsKey(buf[i])) idx.add(i)
            val keep = ArrayList<Int>()
            for (k in idx.indices) {
                val i = idx[k]
                val skip = i > 0 && ((buf[i] == 'u' && buf[i - 1] == 'q') || (buf[i] == 'i' && buf[i - 1] == 'g')) && k + 1 < idx.size
                if (!skip) keep.add(i)
            }
            idx = keep
            if (idx.isNotEmpty()) {
                var pos = -1
                for (i in idx) if (MODS.indexOf(buf[i]) >= 0) pos = i
                if (pos < 0) {
                    pos = when (idx.size) {
                        1 -> idx[0]
                        2 -> {
                            val fin = idx[1] != buf.size - 1
                            val pair = "" + buf[idx[0]] + buf[idx[1]]
                            if (fin || pair == "oa" || pair == "oe" || pair == "uy") idx[1] else idx[0]
                        }
                        else -> idx[1]
                    }
                }
                val s = TONES[buf[pos]]
                if (s != null) buf[pos] = s[tone]
            }
        }
        val sb = StringBuilder()
        for (i in buf.indices) sb.append(if (caps[i]) Character.toUpperCase(buf[i]) else buf[i])
        return sb.toString()
    }
}
