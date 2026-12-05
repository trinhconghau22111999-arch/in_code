package Com.hau.name

import android.content.Context

/** Cai dat chup anh khi quet: bat/tat + muc phong to luc quet (anh chup luon la goc 1x). */
object ScanPhotoSettings {
    private const val PREFS_NAME = "scan_photo_settings"
    private const val KEY_ENABLED = "photo_enabled"
    private const val KEY_ZOOM = "scan_zoom"

    const val DEFAULT_ZOOM = 2.0f
    val ZOOM_CHOICES = listOf(1.0f, 1.5f, 2.0f, 3.0f, 4.0f)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_ENABLED, false)
    fun setEnabled(c: Context, v: Boolean) { prefs(c).edit().putBoolean(KEY_ENABLED, v).apply() }

    fun getZoom(c: Context): Float = prefs(c).getFloat(KEY_ZOOM, DEFAULT_ZOOM)
    fun setZoom(c: Context, v: Float) { prefs(c).edit().putFloat(KEY_ZOOM, v).apply() }
}
