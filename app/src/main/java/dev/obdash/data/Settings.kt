package dev.obdash.data

import android.content.Context
import androidx.core.content.edit
import dev.obdash.bt.Radio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class SavedAdapter(val address: String, val name: String, val radio: Radio, val addressType: Int = dev.obdash.bt.Bt.UNKNOWN)

data class Prefs(
    val adapter: SavedAdapter?, val protocol: Char?, val lastDashboard: Long, val autoLog: Boolean, val keepScreenOn: Boolean, val logged: Set<String>,
    /** Minutes per data log file; 0 is off. */
    val dataLog: Int = 0, val sound: Boolean = true, val gps: Boolean = false, val look: String = "BLACK", val gauges: String = "MODERN",
    /** [main] and [second] are the colors of the custom theme. */ val theme: String = "SIGNATURE", val main: Int = 0xFF1AA0E0.toInt(), val second: Int = 0xFFF26A0E.toInt(), val custom: List<dev.obdash.obd.CustomSensor> = emptyList(),
    val uploadUrl: String = "", val uploadWifi: Boolean = true, val uploadNote: String = "",
    val speed: dev.obdash.obd.PollSpeed = dev.obdash.obd.PollSpeed.AUTO,
    /** A built-in tone's name or the address of a sound on the phone, and its volume in percent. */
    val warnSound: String = "BEEPS", val warnVolume: Int = 50,
    /** Learned per adapter: the most sensors it takes in one request. */
    val batchCap: Int = 6,
    val vehicle: Long = 1, val readVin: ReadVin = ReadVin.OFF, /** The vehicle to start with; 0 for the last one used. */ val start: Long = 0, val recalls: Boolean = true,
    /** Units changed from their defaults, by [dev.obdash.obd.Units.Choice.key]. */
    val units: Map<String, String> = emptyMap(),
)

private val LEARNED = listOf("speed", "batchCap", "tune", "stats")
private val ADAPTER = listOf("addr", "name", "radio", "addrType")
/** Settings that belong to one vehicle. The one in use has them under these names, the others under "v2.addr" and so on. */
private val PER_VEHICLE = ADAPTER + LEARNED + listOf("protocol", "dash", "logged", "custom", "fit", "search", "kind", "offered")

/** Whether to read the VIN after connecting. KNOWN only loads saved vehicles, ANY also asks about new ones. "byVin", up to 0.5.3, was KNOWN. */
enum class ReadVin { OFF, KNOWN, ANY }

/** Small settings. Demo mode is deliberately not here: it is never remembered. */
class Settings(c: Context) {
    private val p = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _f = MutableStateFlow(read()); val flow: StateFlow<Prefs> = _f
    val now get() = _f.value

    private fun read() = Prefs(
        p.getString("addr", null)?.let { a -> SavedAdapter(a, p.getString("name", null) ?: a, runCatching { Radio.valueOf(p.getString("radio", "")!!) }.getOrDefault(Radio.CLASSIC), p.getInt("addrType", dev.obdash.bt.Bt.UNKNOWN)) },
        p.getString("protocol", null)?.firstOrNull(), p.getLong("dash", 0), p.getBoolean("auto", false), p.getBoolean("screen", true),
        p.getStringSet("logged", null)?.toSet() ?: Presets.defaultLogged,
        p.getInt("dataLog", 0), p.getBoolean("sound", true), p.getBoolean("gps", false), p.getString("look", null) ?: "BLACK", p.getString("gauges", null) ?: "MODERN", p.getString("theme", null) ?: "SIGNATURE", p.getInt("main", 0xFF1AA0E0.toInt()), p.getInt("second", 0xFFF26A0E.toInt()),
        runCatching { json.decodeFromString<List<dev.obdash.obd.CustomSensor>>(p.getString("custom", null) ?: "[]") }.getOrDefault(emptyList()),
        p.getString("uploadUrl", null) ?: "", p.getBoolean("uploadWifi", true), p.getString("uploadNote", null) ?: "",
        dev.obdash.obd.PollSpeed.entries.firstOrNull { it.name == p.getString("speed", null) } ?: dev.obdash.obd.PollSpeed.AUTO,
        p.getString("warnSound", null) ?: "BEEPS", p.getInt("warnVolume", 50), p.getInt("batchCap", 6),
        p.getLong("vehicle", 1), p.getString("readVin", null)?.let { n -> ReadVin.entries.firstOrNull { it.name == n } } ?: if (p.getBoolean("byVin", false)) ReadVin.KNOWN else ReadVin.OFF, p.getLong("start", 0), p.getBoolean("recalls", true),
        runCatching { json.decodeFromString<Map<String, String>>(p.getString("units", null) ?: "{}") }.getOrDefault(emptyMap()).also { dev.obdash.obd.Units.chosen = it },
    )
    private fun put(f: android.content.SharedPreferences.Editor.() -> Unit) { p.edit { f() }; _f.value = read() }
    fun adapter(a: SavedAdapter) = put { putString("addr", a.address); putString("name", a.name); putString("radio", a.radio.name); putInt("addrType", a.addressType); remove("protocol"); if (a.address != now.adapter?.address) { for (k in LEARNED) remove(k) } }
    /** What was learned about this adapter. Kept out of [Prefs] because it changes constantly and no screen reads it from there. */
    fun tune(): dev.obdash.obd.Tune = runCatching { json.decodeFromString<dev.obdash.obd.Tune>(p.getString("tune", null)!!) }.getOrDefault(dev.obdash.obd.Tune())
    fun stats(): dev.obdash.obd.AdapterStats = runCatching { json.decodeFromString<dev.obdash.obd.AdapterStats>(p.getString("stats", null)!!) }.getOrDefault(dev.obdash.obd.AdapterStats())
    fun learned(t: dev.obdash.obd.Tune, s: dev.obdash.obd.AdapterStats) = p.edit { putString("tune", json.encodeToString(t)); putString("stats", json.encodeToString(s)) }
    fun forgetLearned() = put { remove("tune"); remove("stats"); remove("batchCap") }
    fun addressType(k: Int) { if (now.adapter?.addressType != k) put { putInt("addrType", k) } }
    fun protocol(c: Char) { if (now.protocol != c) put { putString("protocol", c.toString()) } }
    fun dashboard(id: Long) { if (now.lastDashboard != id) put { putLong("dash", id) } }
    fun autoLog(b: Boolean) = put { putBoolean("auto", b) }
    fun keepScreenOn(b: Boolean) = put { putBoolean("screen", b) }
    fun dataLog(n: Int) = put { putInt("dataLog", n) }
    fun speed(s: dev.obdash.obd.PollSpeed) = put { putString("speed", s.name) }
    fun sound(b: Boolean) = put { putBoolean("sound", b) }
    fun warnSound(s: String) = put { putString("warnSound", s) }
    /** Sensors checked on the graphs page, in the order they were checked. */
    var graphed: List<String> get() = p.getString("graphed", null)?.split(' ')?.filter { it.isNotEmpty() } ?: listOf("010C", "010D", "0111", "0104"); set(l) = p.edit { putString("graphed", l.distinct().joinToString(" ")) }
    fun readVin(r: ReadVin) = put { putString("readVin", r.name) }
    fun start(id: Long) = put { putLong("start", id) }
    fun recalls(b: Boolean) = put { putBoolean("recalls", b) }
    /** True until the starting page of a new vehicle has been matched to what that vehicle reports. */
    var fit get() = p.getBoolean("fit", false); set(b) = p.edit { putBoolean("fit", b) }
    /** True once Engine pages saved up to 0.5.1 have been given throttle, so taking it off again lasts. */
    var throttleAdded get() = p.getBoolean("throttleAdded", false); set(b) = p.edit { putBoolean("throttleAdded", b) }
    /** The hidden sensor search of this vehicle. Kept out of [Prefs] because it changes constantly. */
    var search: dev.obdash.obd.Search get() = runCatching { json.decodeFromString<dev.obdash.obd.Search>(p.getString("search", null)!!) }.getOrDefault(dev.obdash.obd.Search()); set(s) = p.edit { putString("search", json.encodeToString(s)) }
    /** What kind of vehicle this is, from its VIN: see Vin.kind. Null until it has been asked. */
    var kind: String? get() = p.getString("kind", null); set(s) = p.edit { putString("kind", s) }
    /** The search for hidden sensors is offered once per vehicle. */
    var offered get() = p.getBoolean("offered", false); set(b) = p.edit { putBoolean("offered", b) }
    private fun android.content.SharedPreferences.Editor.copy(from: String, to: String) { when (val v = p.all[from]) { null -> remove(to); is String -> putString(to, v); is Int -> putInt(to, v); is Long -> putLong(to, v); is Boolean -> putBoolean(to, v)
        is Set<*> -> putStringSet(to, v.map { it as String }.toSet()); else -> error("Unexpected setting $from") } }
    /** Puts the current vehicle's settings away and takes out the other's. */
    fun useVehicle(id: Long) { val old = now.vehicle; if (id != old) put { for (k in PER_VEHICLE) { copy(k, "v$old.$k"); copy("v$id.$k", k); remove("v$id.$k") }; putLong("vehicle", id) } }
    /** A new vehicle starts with the adapter in use, since most people move one adapter around. */
    fun newVehicle(id: Long) = put { for (k in ADAPTER + LEARNED) copy(k, "v$id.$k"); putBoolean("v$id.fit", true) }
    fun dropVehicle(id: Long) = put { for (k in PER_VEHICLE) remove("v$id.$k") }
    fun batchCap(n: Int) = put { putInt("batchCap", n) }
    fun warnVolume(n: Int) = put { putInt("warnVolume", n.coerceIn(0, 100)) }
    fun gps(b: Boolean) = put { putBoolean("gps", b) }
    fun unit(key: String, shown: String) = put { putString("units", json.encodeToString(now.units + (key to shown))) }
    fun look(s: String) = put { putString("look", s) }
    fun theme(s: String) = put { putString("theme", s) }
    fun ownColors(main: Int, second: Int) = put { putString("theme", "CUSTOM"); putInt("main", main); putInt("second", second) }
    fun gauges(s: String) = put { putString("gauges", s) }
    fun custom(l: List<dev.obdash.obd.CustomSensor>) = put { putString("custom", json.encodeToString(l)) }
    fun upload(url: String, wifi: Boolean) = put { putString("uploadUrl", url); putBoolean("uploadWifi", wifi); if (url != now.uploadUrl) remove("uploadNote") }
    fun uploadNote(s: String) = put { putString("uploadNote", s) }
    fun logged(s: Set<String>) = put { putStringSet("logged", s) }
}
