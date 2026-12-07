package Com.hau.name

import android.content.Context

/** Cai dat nut Chup (doc chu trong khung) tren man quet: mac dinh AN. */
object CaptureButtonSettings {
    private const val PREFS_NAME = "capture_button_settings"
    private const val KEY_VISIBLE = "visible"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isVisible(c: Context): Boolean = prefs(c).getBoolean(KEY_VISIBLE, false)
    fun setVisible(c: Context, v: Boolean) { prefs(c).edit().putBoolean(KEY_VISIBLE, v).apply() }
}
