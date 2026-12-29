package dev.obdash.obd

import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/** Unit conversion for display. Values are always stored and exported in the sensor's own unit. */
object Units {
    private class Conv(val from: String, val to: String, val f: (Double) -> Double, val inv: (Double) -> Double)

    private val all = listOf(
        Conv("°C", "°F", { it * 9 / 5 + 32 }, { (it - 32) * 5 / 9 }),
        Conv("km/h", "mph", { it * 0.621371 }, { it / 0.621371 }),
        Conv("m", "ft", { it * 3.28084 }, { it / 3.28084 }),
        Conv("Nm", "lb·ft", { it * 0.737562 }, { it / 0.737562 }),
        Conv("lb·ft", "Nm", { it / 0.737562 }, { it * 0.737562 }),
        Conv("km", "mi", { it * 0.621371 }, { it / 0.621371 }),
        Conv("kPa", "psi", { it * 0.1450377 }, { it / 0.1450377 }),
        Conv("kPa", "inHg", { it * 0.2952998 }, { it / 0.2952998 }),
        Conv("V", "mV", { it * 1000 }, { it / 1000 }),
        Conv("g/s", "lb/min", { it * 0.1322774 }, { it / 0.1322774 }),
        Conv("L/h", "gal/h", { it * 0.264172 }, { it / 0.264172 }),
        Conv("mpg", "L/100km", { if (it > 0) 235.2146 / it else Double.NaN }, { if (it > 0) 235.2146 / it else Double.NaN }),
    )

    /** One row in the settings: the unit its sensors use and the units to pick from. The first is the default. */
    class Choice(val key: String, val name: String, val base: String, val units: List<String>)
    /** US units first, except where Celsius is the usual one: catalysts run far hotter than anything else here. */
    val choices = listOf(
        Choice("speed", "Speed", "km/h", listOf("mph", "km/h")), Choice("distance", "Distance", "km", listOf("mi", "km")), Choice("economy", "Fuel economy", "mpg", listOf("mpg", "L/100km")),
        Choice("fuel", "Fuel rate", "L/h", listOf("gal/h", "L/h")), Choice("temp", "Coolant, oil and air", "°C", listOf("°F", "°C")), Choice("cat", "Catalyst temperature", "°C", listOf("°C", "°F")),
        Choice("pressure", "Pressure", "kPa", listOf("psi", "kPa", "inHg")), Choice("altitude", "Altitude", "m", listOf("ft", "m")), Choice("torque", "Torque", "lb·ft", listOf("lb·ft", "Nm")),
    )
    private val byKey = choices.associateBy { it.key }
    /** Picked in the settings, by [Choice.key]. Anything missing is at its default. */
    @Volatile var chosen: Map<String, String> = emptyMap()

    fun choice(s: Sensor): Choice? = when (s.unit) {
        "°C" -> byKey[if (s.max >= 500) "cat" else "temp"]
        "Nm" -> byKey["torque"] // Torque comes in both units, depending on the sensor.
        else -> choices.firstOrNull { it.base == s.unit }
    }
    fun picked(c: Choice): String = chosen[c.key]?.takeIf { it in c.units } ?: c.units[0]
    /** The unit to show a sensor in. */
    fun shown(s: Sensor): String = choice(s)?.let(::picked) ?: s.unit
    fun digits(s: Sensor, u: String) = if (u == s.unit) s.decimals else if (u == "mV") 0 else if (u in listOf("gal/h", "psi", "inHg", "lb/min")) s.decimals + 1 else s.decimals
    /** A reading as people see it, like "62 mph". */
    fun text(s: Sensor, v: Double): String { val u = shown(s); return format(convert(v, s.unit, u), digits(s, u)) + " " + u }
    /** The end of a sensor's usual range, moved to a round number in the unit shown: 120 mph, not 124.27. */
    fun end(v: Double, from: String, to: String): Double {
        val c = convert(v, from, to); if (from == to || c == 0.0 || !c.isFinite()) return v
        val p = 10.0.pow(floor(log10(abs(c))) - 1); return back((c / p).roundToLong() * p, from, to)
    }
    /** The same sensor in the unit shown. Pair it with [values]. */
    fun view(s: Sensor): Sensor { val u = shown(s); if (u == s.unit) return s
        val a = convert(s.min, s.unit, u); val b = convert(s.max, s.unit, u); val lo = if (a.isFinite()) a else 0.0
        return s.copy(unit = u, min = minOf(lo, b), max = maxOf(lo, b), decimals = digits(s, u)) }
    /** Readings of [s] in the unit shown. Standing still has no L/100km, so those are left out. */
    fun values(s: Sensor, l: List<Pair<Long, Double>>): List<Pair<Long, Double>> { val u = shown(s); return if (u == s.unit) l else l.mapNotNull { (t, v) -> convert(v, s.unit, u).takeIf { it.isFinite() }?.let { t to it } } }

    fun options(unit: String): List<String> = listOf(unit) + all.filter { it.from == unit }.map { it.to }

    fun convert(v: Double, from: String, to: String): Double =
        if (from == to) v else all.firstOrNull { it.from == from && it.to == to }?.f?.invoke(v) ?: v

    fun back(v: Double, base: String, shown: String): Double =
        if (base == shown) v else all.firstOrNull { it.from == base && it.to == shown }?.inv?.invoke(v) ?: v

    fun format(v: Double, decimals: Int): String {
        if (!v.isFinite()) return "—"
        val s = fixed(v, decimals)
        return if (s.startsWith("-") && s.drop(1).all { it == '0' || it == '.' }) s.drop(1) else s
    }
}
