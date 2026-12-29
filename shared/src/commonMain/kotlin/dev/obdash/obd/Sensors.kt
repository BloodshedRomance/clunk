package dev.obdash.obd

import kotlin.concurrent.Volatile

/** How often a sensor is worth asking for. Fast-moving signals get more of the adapter's limited bandwidth. */
enum class Pace(val targetMs: Long) { FAST(0), MEDIUM(500), SLOW(5000), /** Sensors nobody has identified yet. */ RARE(10_000) }

/**
 * One readable value. [key] is stable and is what gets logged: "010C" for a whole PID,
 * "0114.v" where one PID carries several values, "calc.trim1" for values worked out in the app.
 */
data class Sensor(
    val key: String,
    val pid: Int?,
    val name: String,
    val short: String,
    val unit: String,
    val min: Double,
    val max: Double,
    val decimals: Int = 0,
    val pace: Pace = Pace.MEDIUM,
    val inputs: List<String> = emptyList(),
    val custom: CustomSensor? = null,
    /** Shown as the average over this long, for readings that swing while what they measure does not. Recordings always keep every reading as it came. */
    val averageMs: Long = 0,
    val decode: (IntArray) -> Double? = { null },
) {
    val isDerived get() = inputs.isNotEmpty()
    val isGps get() = key.startsWith("gps.")
    /** Each of [l] as the average of itself and the readings up to [averageMs] before it. Gaps stay gaps. */
    fun averaged(l: List<Pair<Long, Double>>): List<Pair<Long, Double>> {
        if (averageMs == 0L) return l
        var first = 0; var sum = 0.0; var n = 0
        return l.map { p -> if (p.second.isNaN()) return@map p
            sum += p.second; n++
            while (l[first].first <= p.first - averageMs) { if (!l[first].second.isNaN()) { sum -= l[first].second; n-- }; first++ }
            p.first to sum / n }
    }
    /** Whether this vehicle can supply it. Values the app works out exist only when everything they need is really measured. */
    fun availableOn(supported: Set<Int>, cat: Map<String, Sensor>): Boolean = when {
        isDerived -> inputs.all { cat[it]?.pid in supported }
        pid != null -> pid in supported
        else -> true
    }
    val isNarrowbandO2 get() = pid in 0x14..0x1B && key.endsWith(".v")
}

object Sensors {
    /** Data bytes returned by each mode 01 PID; needed to split multi-PID replies. */
    val lengths: Map<Int, Int> = buildMap {
        for (p in listOf(0x00, 0x20, 0x40, 0x60, 0x80, 0xA0, 0xC0, 0x01, 0x41)) put(p, 4)
        for (p in listOf(0x02, 0x03, 0x0C, 0x10, 0x1F, 0x21, 0x22, 0x23, 0x31, 0x32, 0x3C, 0x3D, 0x3E, 0x3F,
            0x42, 0x43, 0x44, 0x4D, 0x4E, 0x53, 0x54, 0x59, 0x5D, 0x5E, 0x63)) put(p, 2)
        for (p in 0x04..0x0B) put(p, 1)
        for (p in listOf(0x0D, 0x0E, 0x0F, 0x11, 0x12, 0x13, 0x1C, 0x1D, 0x1E, 0x2C, 0x2D, 0x2E, 0x2F, 0x30, 0x33,
            0x45, 0x46, 0x47, 0x48, 0x49, 0x4A, 0x4B, 0x4C, 0x51, 0x52, 0x5A, 0x5B, 0x5C, 0x61, 0x62)) put(p, 1)
        for (p in 0x14..0x1B) put(p, 2)
        for (p in 0x24..0x2B) put(p, 4)
        for (p in 0x34..0x3B) put(p, 4)
        for (p in listOf(0x4F, 0x50)) put(p, 4)
        for (p in 0x55..0x58) put(p, 2)
    }

    private fun key(pid: Int) = "01" + hex(pid, 2)
    private fun pct(b: IntArray) = b[0] * 100.0 / 255
    private fun trim(x: Int) = x * 100.0 / 128 - 100
    private fun u16(b: IntArray) = b[0] * 256 + b[1]
    private fun s(
        pid: Int, name: String, short: String, unit: String, min: Double, max: Double, dec: Int = 0,
        pace: Pace = Pace.MEDIUM, sub: String = "", d: (IntArray) -> Double?,
    ) = Sensor(key(pid) + sub, pid, name, short, unit, min, max, dec, pace, decode = d)

    private fun fixed(): List<Sensor> = listOf(
        s(0x04, "Engine load", "Load", "%", 0.0, 100.0, 0, Pace.FAST, d = ::pct),
        s(0x05, "Coolant temperature", "Coolant", "°C", -40.0, 130.0, 0, Pace.SLOW) { it[0] - 40.0 },
        s(0x06, "Short-term fuel trim, bank 1", "STFT B1", "%", -25.0, 25.0, 1, Pace.FAST) { trim(it[0]) },
        s(0x07, "Long-term fuel trim, bank 1", "LTFT B1", "%", -25.0, 25.0, 1) { trim(it[0]) },
        s(0x08, "Short-term fuel trim, bank 2", "STFT B2", "%", -25.0, 25.0, 1, Pace.FAST) { trim(it[0]) },
        s(0x09, "Long-term fuel trim, bank 2", "LTFT B2", "%", -25.0, 25.0, 1) { trim(it[0]) },
        s(0x0A, "Fuel pressure", "Fuel press", "kPa", 0.0, 765.0) { it[0] * 3.0 },
        s(0x0B, "Intake manifold pressure", "MAP", "kPa", 0.0, 110.0, 0, Pace.FAST) { it[0].toDouble() },
        s(0x0C, "Engine speed", "RPM", "rpm", 0.0, 6000.0, 0, Pace.FAST) { u16(it) / 4.0 },
        s(0x0D, "Vehicle speed", "Speed", "km/h", 0.0, 200.0, 0, Pace.FAST) { it[0].toDouble() },
        s(0x0E, "Timing advance", "Timing", "°", -64.0, 64.0, 1, Pace.FAST) { it[0] / 2.0 - 64 },
        s(0x0F, "Intake air temperature", "Intake air", "°C", -40.0, 100.0, 0, Pace.SLOW) { it[0] - 40.0 },
        s(0x10, "Mass air flow", "MAF", "g/s", 0.0, 300.0, 1, Pace.FAST) { u16(it) / 100.0 },
        s(0x11, "Throttle position", "Throttle", "%", 0.0, 100.0, 0, Pace.FAST, d = ::pct),
        s(0x1F, "Time since engine start", "Run time", "s", 0.0, 7200.0, 0, Pace.SLOW) { u16(it).toDouble() },
        s(0x21, "Distance with warning light on", "MIL dist", "km", 0.0, 1000.0, 0, Pace.SLOW) { u16(it).toDouble() },
        s(0x2E, "Commanded evaporative purge", "Purge", "%", 0.0, 100.0, d = ::pct),
        // Fuel sloshes in the tank, so the bare reading jumps up and down on the road.
        s(0x2F, "Fuel level", "Fuel", "%", 0.0, 100.0, 0, Pace.SLOW, d = ::pct).copy(averageMs = 60_000),
        s(0x31, "Distance since codes cleared", "Since clear", "km", 0.0, 65535.0, 0, Pace.SLOW) { u16(it).toDouble() },
        s(0x33, "Barometric pressure", "Baro", "kPa", 50.0, 110.0, 0, Pace.SLOW) { it[0].toDouble() },
        s(0x3C, "Catalyst temperature, bank 1 sensor 1", "Cat B1S1", "°C", 0.0, 1000.0) { u16(it) / 10.0 - 40 },
        s(0x3D, "Catalyst temperature, bank 2 sensor 1", "Cat B2S1", "°C", 0.0, 1000.0) { u16(it) / 10.0 - 40 },
        s(0x3E, "Catalyst temperature, bank 1 sensor 2", "Cat B1S2", "°C", 0.0, 1000.0) { u16(it) / 10.0 - 40 },
        s(0x3F, "Catalyst temperature, bank 2 sensor 2", "Cat B2S2", "°C", 0.0, 1000.0) { u16(it) / 10.0 - 40 },
        s(0x42, "Control module voltage", "Voltage", "V", 8.0, 16.0, 1, Pace.SLOW) { u16(it) / 1000.0 },
        s(0x43, "Absolute load", "Abs load", "%", 0.0, 100.0) { u16(it) * 100.0 / 255 },
        s(0x44, "Commanded air-fuel ratio", "Lambda cmd", "λ", 0.5, 1.5, 2) { u16(it) / 32768.0 },
        s(0x45, "Relative throttle position", "Rel throttle", "%", 0.0, 100.0, d = ::pct),
        s(0x46, "Outside air temperature", "Outside", "°C", -40.0, 60.0, 0, Pace.SLOW) { it[0] - 40.0 },
        s(0x49, "Accelerator pedal D", "Pedal D", "%", 0.0, 100.0, d = ::pct),
        s(0x4C, "Commanded throttle", "Throttle cmd", "%", 0.0, 100.0, d = ::pct),
        s(0x52, "Ethanol in fuel", "Ethanol", "%", 0.0, 100.0, 0, Pace.SLOW, d = ::pct),
        s(0x5C, "Engine oil temperature", "Oil", "°C", -40.0, 150.0, 0, Pace.SLOW) { it[0] - 40.0 },
        s(0x5E, "Fuel rate", "Fuel rate", "L/h", 0.0, 60.0, 1) { u16(it) / 20.0 },
        s(0x61, "Driver demanded torque", "Torque req", "%", -10.0, 100.0) { it[0] - 125.0 },
        s(0x62, "Actual engine torque", "Torque %", "%", -10.0, 100.0, 0, Pace.FAST) { it[0] - 125.0 },
        s(0x63, "Engine reference torque", "Torque ref", "Nm", 0.0, 1000.0, 0, Pace.SLOW) { u16(it).toDouble() },
        // These appear only on vehicles that report fuel flow or torque themselves. Nothing here is estimated.
        // Below zero is vacuum, above zero is boost. Both pressures are measured.
        Sensor("calc.boost", null, "Vacuum or boost", "Vac/boost", "kPa", -100.0, 150.0, 0, inputs = listOf("010B", "0133")),
        Sensor("calc.mpg", null, "Fuel economy now", "MPG", "mpg", 0.0, 50.0, 1, inputs = listOf("010D", "015E")),
        Sensor("calc.torque", null, "Engine torque", "Torque", "lb·ft", 0.0, 500.0, 0, inputs = listOf("0162", "0163")),
        Sensor("calc.hp", null, "Engine horsepower", "HP", "hp", 0.0, 400.0, 0, inputs = listOf("0162", "0163", "010C")),
        Sensor("gps.speed", null, "GPS speed", "GPS speed", "km/h", 0.0, 200.0, 0),
        Sensor("gps.alt", null, "GPS altitude", "Altitude", "m", 0.0, 3000.0, 0),
        Sensor("gps.heading", null, "GPS heading", "Heading", "°", 0.0, 360.0, 0),
        Sensor("gps.accuracy", null, "GPS accuracy", "GPS acc", "m", 0.0, 50.0, 0),
        Sensor("gps.lat", null, "GPS latitude", "Latitude", "deg", -90.0, 90.0, 6),
        Sensor("gps.lon", null, "GPS longitude", "Longitude", "deg", -180.0, 180.0, 6),
        Sensor("calc.trim1", null, "Combined fuel trim, bank 1", "Trim B1", "%", -35.0, 35.0, 1, inputs = listOf("0106", "0107")),
        Sensor("calc.trim2", null, "Combined fuel trim, bank 2", "Trim B2", "%", -35.0, 35.0, 1, inputs = listOf("0108", "0109")),
    )

    /**
     * Bank and position of an O2 PID. PID 13 vehicles have 2 banks of 4; PID 1D vehicles have 4 banks of 2,
     * so the same PID means a different sensor and the label must follow what the vehicle reports.
     */
    fun o2Position(pid: Int, fourBanks: Boolean): Pair<Int, Int> {
        val i = (pid - 0x14) and 7
        return if (fourBanks) (i / 2 + 1) to (i % 2 + 1) else (i / 4 + 1) to (i % 4 + 1)
    }

    private fun o2(fourBanks: Boolean): List<Sensor> = (0x14..0x1B).flatMap { pid ->
        val (b, n) = o2Position(pid, fourBanks)
        listOf(
            s(pid, "O2 voltage, bank $b sensor $n", "O2 B${b}S$n", "V", 0.0, 1.0, 2, Pace.FAST, ".v") { it[0] / 200.0 },
            // FF means "this sensor is not used in the trim calculation", which is not the same as 99 %.
            s(pid, "O2 short-term trim, bank $b sensor $n", "O2 STFT B${b}S$n", "%", -25.0, 25.0, 1, Pace.FAST, ".t") {
                if (it[1] == 0xFF) null else trim(it[1])
            },
        )
    }

    private val twoBank = (fixed() + o2(false)).associateBy { it.key }
    private val fourBank = (fixed() + o2(true)).associateBy { it.key }

    @Volatile private var custom: Map<String, Sensor> = emptyMap()
    @Volatile private var both = twoBank to fourBank
    fun setCustom(l: List<CustomSensor>) { custom = l.filter { it.problem() == null }.associate { it.key to it.sensor() }; both = (twoBank + custom) to (fourBank + custom) }

    fun catalog(fourBanks: Boolean = false): Map<String, Sensor> = if (fourBanks) both.second else both.first

    fun derive(key: String, get: (String) -> Double?): Double? = when (key) {
        "calc.trim1", "calc.trim2" -> {
            val inputs = twoBank.getValue(key).inputs.map(get)
            if (inputs.any { it == null }) null else inputs.sumOf { it!! }
        }
        "calc.boost" -> { val map = get("010B"); val air = get("0133"); if (map == null || air == null) null else map - air }
        "calc.mpg" -> { // At a standstill distance per fuel means nothing, so there is no value rather than a zero.
            val kmh = get("010D"); val lph = get("015E"); if (kmh == null || lph == null || lph < 0.05 || kmh < 5) null else kmh * 0.621371 / (lph * 0.264172)
        }
        "calc.torque", "calc.hp" -> {
            val pct = get("0162"); val ref = get("0163"); val rpm = if (key == "calc.hp") get("010C") else 0.0
            if (pct == null || ref == null || rpm == null) null else (pct / 100 * ref * 0.737562).let { if (key == "calc.hp") it * rpm / 5252 else it }
        }
        else -> null
    }
}
