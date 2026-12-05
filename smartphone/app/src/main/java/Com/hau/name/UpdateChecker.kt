package Com.hau.name

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Kiểm tra bản mới nhất trên GitHub Releases, tải smartphone.apk và mở trình cài đặt.
 * Phiên bản đang chạy đọc từ assets/build-info.json (CI ghi lúc build).
 * Các hàm mạng phải chạy NGOÀI luồng chính.
 */
object UpdateChecker {

    data class Status(val current: String, val latest: String, val hasUpdate: Boolean, val apkUrl: String?)

    private const val DEFAULT_REPO = "trinhconghau22111999-arch/in_code"

    private fun currentInfo(ctx: Context): Pair<String, String> = try {
        val txt = ctx.assets.open("build-info.json").bufferedReader().use { it.readText() }
        val o = JSONObject(txt)
        Pair(o.getString("tag"), o.optString("repo", DEFAULT_REPO))
    } catch (e: Exception) {
        Pair("dev", DEFAULT_REPO)
    }

    fun check(ctx: Context): Status {
        val (current, repo) = currentInfo(ctx)
        val conn = URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "nhan-nhap-lieu")
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val o = JSONObject(body)
        val latest = o.getString("tag_name")
        val assets = o.getJSONArray("assets")
        var apk: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.getString("name") == "smartphone.apk") apk = a.getString("browser_download_url")
        }
        return Status(current, latest, latest != current && apk != null, apk)
    }

    /** Tải APK về thư mục updates của app (đi theo các chuyển hướng của GitHub). */
    fun download(ctx: Context, url: String): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val dir = File(base, "updates")
        dir.mkdirs()
        val dest = File(dir, "smartphone.apk")
        if (dest.exists()) dest.delete()

        var target = url
        var redirects = 0
        var conn: HttpURLConnection
        while (true) {
            conn = URL(target).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "nhan-nhap-lieu")
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            val code = conn.responseCode
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                target = conn.getHeaderField("Location")
                conn.disconnect()
                redirects++
                if (redirects > 5) throw IllegalStateException("qua nhieu chuyen huong")
                continue
            }
            if (code != 200) throw IllegalStateException("HTTP $code")
            break
        }
        conn.inputStream.use { input -> dest.outputStream().use { out -> input.copyTo(out) } }
        return dest
    }

    /** Mở trình cài đặt cho file APK qua FileProvider (đã khai báo trong manifest). */
    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }
}
