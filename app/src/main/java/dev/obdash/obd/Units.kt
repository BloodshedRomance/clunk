package dev.obdash.obd

import java.util.Locale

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

    fun options(unit: String): List<String> = listOf(unit) + all.filter { it.from == unit }.map { it.to }

    fun convert(v: Double, from: String, to: String): Double =
        if (from == to) v else all.firstOrNull { it.from == from && it.to == to }?.f?.invoke(v) ?: v

    fun back(v: Double, base: String, shown: String): Double =
        if (base == shown) v else all.firstOrNull { it.from == base && it.to == shown }?.inv?.invoke(v) ?: v

    fun format(v: Double, decimals: Int): String {
        val s = String.format(Locale.US, "%.${decimals}f", v)
        return if (s.startsWith("-") && s.drop(1).all { it == '0' || it == '.' }) s.drop(1) else s
    }
}
