package dev.obdash.data

import android.content.Context
import androidx.core.content.edit
import dev.obdash.bt.Radio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class SavedAdapter(val address: String, val name: String, val radio: Radio, val addressType: Int = dev.obdash.bt.Bt.UNKNOWN)

data class Prefs(
    val adapter: SavedAdapter?, val protocol: Char?, val lastDashboard: Long, val autoLog: Boolean, val keepScreenOn: Boolean, val logged: Set<String>,
)

/** Small settings. Demo mode is deliberately not here: it is never remembered. */
class Settings(c: Context) {
    private val p = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _f = MutableStateFlow(read()); val flow: StateFlow<Prefs> = _f
    val now get() = _f.value

    private fun read() = Prefs(
        p.getString("addr", null)?.let { a -> SavedAdapter(a, p.getString("name", null) ?: a, runCatching { Radio.valueOf(p.getString("radio", "")!!) }.getOrDefault(Radio.CLASSIC), p.getInt("addrType", dev.obdash.bt.Bt.UNKNOWN)) },
        p.getString("protocol", null)?.firstOrNull(), p.getLong("dash", 0), p.getBoolean("auto", false), p.getBoolean("screen", true),
        p.getStringSet("logged", null)?.toSet() ?: Presets.defaultLogged,
    )
    private fun put(f: android.content.SharedPreferences.Editor.() -> Unit) { p.edit { f() }; _f.value = read() }
    fun adapter(a: SavedAdapter) = put { putString("addr", a.address); putString("name", a.name); putString("radio", a.radio.name); putInt("addrType", a.addressType); remove("protocol") }
    fun addressType(k: Int) { if (now.adapter?.addressType != k) put { putInt("addrType", k) } }
    fun protocol(c: Char) { if (now.protocol != c) put { putString("protocol", c.toString()) } }
    fun dashboard(id: Long) { if (now.lastDashboard != id) put { putLong("dash", id) } }
    fun autoLog(b: Boolean) = put { putBoolean("auto", b) }
    fun keepScreenOn(b: Boolean) = put { putBoolean("screen", b) }
    fun logged(s: Set<String>) = put { putStringSet("logged", s) }
}
