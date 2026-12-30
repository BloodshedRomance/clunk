package dev.obdash.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** What a VIN says by itself, worked out without any connection. */
object Vin {
    private val shape = Regex("[A-HJ-NPR-Z0-9]{17}")
    fun clean(s: String) = s.uppercase().filter { it.isLetterOrDigit() }
    fun problem(v: String): String? = when {
        v.length != 17 -> "A VIN has 17 characters, this has ${v.length}"
        !shape.matches(v) -> "A VIN never contains I, O or Q"
        v[0] in '1'..'5' && !checks(v) -> "One of the characters looks wrong"
        else -> null
    }

    /** The ninth character is a checksum on vehicles built for North America. */
    private fun checks(v: String): Boolean {
        val w = intArrayOf(8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2)
        val n = v.indices.sumOf { i -> w[i] * (if (v[i].isDigit()) v[i] - '0' else letter(v[i])) } % 11
        return v[8] == if (n == 10) 'X' else '0' + n
    }
    private fun letter(c: Char) = when (c) { in 'A'..'H' -> c - 'A' + 1; in 'J'..'N' -> c - 'J' + 1; 'P' -> 7; 'R' -> 9; else -> c - 'S' + 2 }

    /** The year letter repeats every 30 years; the seventh character tells the two rounds apart, in North America only. */
    fun year(v: String): Int? {
        if (v.length != 17 || v[0] !in '1'..'5') return null
        val i = "ABCDEFGHJKLMNPRSTVWXY123456789".indexOf(v[9]); return if (i < 0) null else (if (v[6].isDigit()) 1980 else 2010) + i
    }

    /** The characters that say what a vehicle is, without the ones that say which one: maker, model, engine and year. Blank if unusable. */
    fun kind(v: String?) = if (v == null || problem(v) != null) "" else v.take(8) + v[9]

    private val makers = listOf("1B7" to "Dodge", "1B3" to "Dodge", "1D3" to "Dodge", "1D4" to "Dodge", "1D7" to "Dodge", "1D8" to "Dodge", "2B3" to "Dodge", "2D" to "Dodge", "3D" to "Dodge",
        "1C6" to "Ram", "3C6" to "Ram", "3C7" to "Ram", "1C4" to "Jeep", "1J" to "Jeep", "1C3" to "Chrysler", "2C3" to "Chrysler", "1F" to "Ford", "2F" to "Ford", "3F" to "Ford",
        "1G1" to "Chevrolet", "1GC" to "Chevrolet", "1GN" to "Chevrolet", "2G1" to "Chevrolet", "3GC" to "Chevrolet", "1GT" to "GMC", "1GK" to "GMC", "1G4" to "Buick", "1G6" to "Cadillac",
        "1H" to "Honda", "2H" to "Honda", "5FN" to "Honda", "JHM" to "Honda", "JT" to "Toyota", "2T" to "Toyota", "4T" to "Toyota", "5T" to "Toyota", "1N" to "Nissan", "JN" to "Nissan", "3N" to "Nissan",
        "JF" to "Subaru", "4S" to "Subaru", "JM" to "Mazda", "KM" to "Hyundai", "5NP" to "Hyundai", "KN" to "Kia", "WBA" to "BMW", "WA" to "Audi", "WV" to "Volkswagen", "3V" to "Volkswagen", "WD" to "Mercedes-Benz", "5YJ" to "Tesla")
    fun maker(v: String) = makers.firstOrNull { v.startsWith(it.first) }?.second
    /** The same from [kind]. */
    fun about(kind: String) = if (kind.length != 9) null else summary(kind.take(8) + "0" + kind[8] + "0000000")
    fun summary(v: String) = listOfNotNull(year(v)?.toString(), maker(v)).joinToString(" ").ifEmpty { null }
}

@Serializable data class Vehicle(val vin: String = "", val name: String = "", val details: String? = null, val id: Long = 1,
    val model: Model? = null, /** Null until looked up. */ val recalls: List<Recall>? = null, /** When, in ms. */ val checked: Long = 0, /** Campaigns the person marked as done or not theirs. */ val settled: Set<String> = emptySet(),
    /** When the person saw no open recalls for this VIN on NHTSA's page, in ms. */ val clear: Long = 0,
    /** Set on a temporary vehicle: the one to go back to. It is forgotten once another is used or the app restarts. */ val back: Long? = null) {
    val temporary get() = back != null
    /** Nobody has said anything about it yet. */
    val blank get() = vin.isEmpty() && name.isBlank() && !temporary
    /** The same entry for another VIN: what was looked up for the old one no longer counts. */
    fun withVin(new: String) = if (new == vin) this else copy(vin = new, details = null, model = null, recalls = null, checked = 0, settled = emptySet(), clear = 0)
    /** NHTSA's page shows none open. Recalls listed later still turn up. */
    fun cleared(now: Long) = copy(settled = settled + recalls.orEmpty().map { it.campaign }, clear = now)
    /** What to call it on screen: its name, or year and maker from its VIN. Empty until one of them is known. */
    val title get() = name.trim().ifEmpty { if (vin.isEmpty()) "" else Vin.summary(vin).orEmpty() }
    val openRecalls get() = recalls.orEmpty().filter { it.campaign !in settled }
}

/** Kept in a file of its own, which Android's cloud backup is told to leave out. Never part of logs, exports or uploads. */
class VehicleStore(c: Context, file: String = FILE) {
    private val p = c.getSharedPreferences(file, Context.MODE_PRIVATE)
    private val f = MutableStateFlow(runCatching { json.decodeFromString<List<Vehicle>>(p.getString("list", null)!!) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: listOf(Vehicle()))
    val flow: StateFlow<List<Vehicle>> = f
    /** Whether anything was ever saved here; false on a new install and right after updating from a version without vehicles. */
    val saved get() = p.contains("list")
    fun get(id: Long) = f.value.firstOrNull { it.id == id }
    @Synchronized private fun put(l: List<Vehicle>) { p.edit().putString("list", json.encodeToString(l)).apply(); f.value = l }
    @Synchronized fun update(id: Long, change: (Vehicle) -> Vehicle) = put(f.value.map { if (it.id == id) change(it).copy(id = id) else it })
    /** Adds a vehicle, or makes sure the one with [id] exists. */
    @Synchronized fun add(name: String, id: Long = f.value.maxOf { it.id } + 1, vin: String = "", back: Long? = null): Long { if (get(id) == null) put(f.value + Vehicle(vin, name, id = id, back = back)) else put(f.value); return id }
    @Synchronized fun remove(id: Long) = put(f.value.filter { it.id != id })
    companion object { const val FILE = "vehicle" }
}

/** The US government's free VIN service. Only ever called when the person taps the button that says so. */
object VinLookup {
    fun fetch(vin: String): String {
        require(Vin.problem(vin) == null)
        val c = URI("https://vpic.nhtsa.dot.gov/api/vehicles/DecodeVinValues/$vin?format=json").toURL().openConnection() as HttpURLConnection
        try { c.connectTimeout = 10_000; c.readTimeout = 20_000; c.instanceFollowRedirects = false
            if (c.responseCode != 200) throw IOException("The service answered ${c.responseCode}")
            return c.inputStream.bufferedReader().use { r -> val b = CharArray(8192); val o = StringBuilder(); while (o.length < 1_000_000) { val n = r.read(b); if (n < 0) break; o.append(b, 0, n) }; o.toString() }
        } finally { c.disconnect() }
    }

    /** "Ford Maverick", the usual thing to call it. */
    fun short(m: Model) = "${if (m.make.length <= 3) m.make else m.make.lowercase().replaceFirstChar { it.uppercase() }} ${m.names.first()}"
    /** Null if the service does not know the vehicle. */
    fun read(vin: String, body: String): Vehicle? {
        val r = json.parseToJsonElement(body).jsonObject["Results"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null
        fun g(k: String) = r[k]?.jsonPrimitive?.content?.trim()?.take(60)?.takeIf { it.isNotEmpty() && it != "null" && it != "Not Applicable" }
        val make = g("Make")?.let { m -> if (m.length <= 3) m else m.lowercase().replaceFirstChar { it.uppercase() } } ?: return null
        val litres = g("DisplacementL")?.toDoubleOrNull()?.let { "%.1fL".format(java.util.Locale.ROOT, it) }
        val name = listOfNotNull(g("ModelYear"), make, g("Model"), g("Series")?.takeIf { it != g("Model") }, litres).joinToString(" ")
        val more = listOfNotNull(g("EngineConfiguration")?.let { if (it.startsWith("V")) "V" + (g("EngineCylinders") ?: "") else it } ?: g("EngineCylinders")?.let { "$it cylinders" },
            listOfNotNull(g("FuelTypePrimary"), g("FuelTypeSecondary")).joinToString(" / ").ifEmpty { null }, g("Trim"), g("BodyClass")?.substringBefore('/'), g("DriveType")?.substringBefore('/'))
        // Recalls can be listed under the plain model name, or with its series: "RAM 1500", "SILVERADO 1500".
        val model = g("Model")?.let { m -> g("ModelYear")?.let { y -> Model(g("Make")!!, listOfNotNull(g("Series")?.let { s -> Regex("\\d{3,4}").find(s) }?.let { "$m ${it.value}" }?.takeIf { !m.contains(Regex("\\d{3,4}")) }, m), y) } }
        return Vehicle(vin, name, more.joinToString(", ").ifEmpty { null }, model = model)
    }
}
