package Com.hau.name

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Luu anh chup khi quet vao Pictures/MayQuet/ (ten = ma + ngay gio), in ma + gio len goc anh. */
object ScanPhotoSaver {
    private const val FOLDER = "MayQuet"

    /** Android 9 tro xuong can quyen ghi bo nho; Android 10+ khong can. */
    fun hasStoragePermission(c: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(c, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    /** Chay tren luong nen. Tra ve Uri (content://...) cua anh da luu, null neu that bai. */
    fun save(context: Context, source: Bitmap, code: String): String? {
        if (!hasStoragePermission(context)) return null
        val now = Date()
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(now)
        val safeCode = code.replace(Regex("[^A-Za-z0-9_-]"), "_").take(60).ifEmpty { "ma" }
        val name = "${safeCode}_$stamp.jpg"
        val bmp = drawOverlay(source, code, SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US).format(now))
        return try {
            val result: String?
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$FOLDER")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    ?: return null
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                result = uri.toString()
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER)
                dir.mkdirs()
                val file = File(dir, name)
                FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                var scanned: String? = null
                val latch = java.util.concurrent.CountDownLatch(1)
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("image/jpeg")) { _, u ->
                    scanned = u?.toString()
                    latch.countDown()
                }
                latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
                result = scanned
            }
            result
        } catch (e: Exception) {
            null
        } finally {
            if (bmp !== source) bmp.recycle()
        }
    }

    private fun drawOverlay(src: Bitmap, code: String, time: String): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true) ?: return src
        val canvas = Canvas(out)
        val textSize = out.width / 28f
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val bg = Paint().apply { color = Color.argb(150, 0, 0, 0) }
        val pad = textSize * 0.5f
        val line1 = code
        val line2 = time
        val w = maxOf(text.measureText(line1), text.measureText(line2)) + pad * 2
        val h = textSize * 2.4f + pad * 2
        val left = 0f
        val top = out.height - h
        canvas.drawRect(left, top, minOf(w, out.width.toFloat()), out.height.toFloat(), bg)
        canvas.drawText(line1, left + pad, top + pad + textSize, text)
        canvas.drawText(line2, left + pad, top + pad + textSize * 2.2f, text)
        return out
    }
}
