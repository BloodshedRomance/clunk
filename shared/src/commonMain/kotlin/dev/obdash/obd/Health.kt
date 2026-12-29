package dev.obdash.obd

/** Emissions self-checks. [ready] is null when this vehicle does not have that monitor. */
data class Monitor(val name: String, val ready: Boolean)
data class Readiness(val milOn: Boolean, val codeCount: Int, val monitors: List<Monitor>)

/** One on-board test result (mode 06): the last measured value against the vehicle's own limits, in raw counts. */
data class TestResult(val mid: Int, val tid: Int, val value: Int, val min: Int, val max: Int) { val passed get() = value in min..max }
data class Misfire(val cylinder: Int, val thisCycle: Int?, val tenCycleAverage: Int?)

/** Null parts were not answered. An empty misfire list with [misfireNote] means unknown, never zero. */
data class Health(val readiness: Readiness?, val misfires: List<Misfire>, val misfireNote: String?, val catalyst: Map<Int, List<TestResult>>)

object HealthParser {
    /** PID 01. Bit layout from SAE J1979; spark-ignition monitors only, diesels use another list. */
    fun readiness(d: IntArray): Readiness? {
        if (d.size < 4) return null
        val m = mutableListOf<Monitor>()
        listOf("Misfire", "Fuel system", "Components").forEachIndexed { i, n -> if (d[1] shr i and 1 == 1) m += Monitor(n, d[1] shr (i + 4) and 1 == 0) }
        if (d[1] and 8 == 0) listOf("Catalyst", "Heated catalyst", "Evaporative system", "Secondary air", "A/C refrigerant", "O2 sensors", "O2 sensor heaters", "EGR")
            .forEachIndexed { i, n -> if (d[2] shr i and 1 == 1) m += Monitor(n, d[3] shr i and 1 == 0) }
        return Readiness(d[0] and 0x80 != 0, d[0] and 0x7F, m)
    }

    /** CAN mode 06 reply: 46, then 9 bytes per test (monitor, test, scaling, value, min, max). */
    fun tests(b: IntArray): List<TestResult> = (1..b.size - 9 step 9).map { i ->
        fun w(o: Int): Int { val v = b[i + o] * 256 + b[i + o + 1]; return if (b[i + 2] >= 0x80 && v >= 0x8000) v - 0x10000 else v }
        TestResult(b[i], b[i + 1], w(3), w(5), w(7))
    }

    /** Monitors A2 to AD are cylinders 1 to 12. Test 0C counts misfires this drive cycle, 0B averages the last ten. */
    fun misfires(all: List<TestResult>): List<Misfire> = all.filter { it.mid in 0xA2..0xAD }.groupBy { it.mid }.toList().sortedBy { it.first }
        .map { (mid, t) -> Misfire(mid - 0xA1, t.firstOrNull { it.tid == 0x0C }?.value, t.firstOrNull { it.tid == 0x0B }?.value) }
}
