package dev.obdash.obd

data class Sample(val key: String, val value: Double, val unit: String, val elapsed: Long)

/** A sensor's recent readings. A NaN value marks a gap: the chart line breaks there. */
class Series(capacity: Int = 4096) {
    private val t = LongArray(capacity); private val v = DoubleArray(capacity); private var head = 0; private var n = 0; private val lock = Lock()
    fun add(time: Long, value: Double) = lock.hold { t[head] = time; v[head] = value; head = (head + 1) % t.size; if (n < t.size) n++; Unit }
    fun lastValue(): Pair<Long, Double>? = lock.hold {
        for (i in 1..n) { val j = (head - i).mod(t.size); if (!v[j].isNaN()) return@hold t[j] to v[j] }
        null
    }
    /** Points in the window plus one on each side, so lines run to the chart edge. */
    fun window(from: Long, to: Long): List<Pair<Long, Double>> = lock.hold {
        val out = ArrayList<Pair<Long, Double>>(); var before: Pair<Long, Double>? = null
        for (i in n downTo 1) {
            val j = (head - i).mod(t.size); val p = t[j] to v[j]
            if (p.first < from) before = p else { before?.let { out += it }; before = null; out += p; if (p.first > to) break }
        }
        out
    }
    fun rate(now: Long, spanMs: Long = 5000): Double = lock.hold {
        var c = 0
        for (i in 1..n) { val j = (head - i).mod(t.size); if (now - t[j] > spanMs) break; if (!v[j].isNaN()) c++ }
        c * 1000.0 / spanMs
    }
}

class LiveStore {
    private val lock = Lock()
    @kotlin.concurrent.Volatile private var series: Map<String, Series> = emptyMap()
    fun series(key: String): Series? = series[key]
    fun add(s: Sample) = (series[s.key] ?: lock.hold { series[s.key] ?: Series().also { series = series + (s.key to it) } }).add(s.elapsed, s.value)
    fun gap(now: Long) = series.values.forEach { it.add(now, Double.NaN) }
    fun clear() = lock.hold { series = emptyMap() }
}
