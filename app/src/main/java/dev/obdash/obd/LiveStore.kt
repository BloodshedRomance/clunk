package dev.obdash.obd

data class Sample(val key: String, val value: Double, val unit: String, val elapsed: Long)

/** A sensor's recent readings. A NaN value marks a gap: the chart line breaks there. */
class Series(capacity: Int = 4096) {
    private val t = LongArray(capacity); private val v = DoubleArray(capacity); private var head = 0; private var n = 0
    @Synchronized fun add(time: Long, value: Double) { t[head] = time; v[head] = value; head = (head + 1) % t.size; if (n < t.size) n++ }
    @Synchronized fun lastValue(): Pair<Long, Double>? {
        for (i in 1..n) { val j = Math.floorMod(head - i, t.size); if (!v[j].isNaN()) return t[j] to v[j] }
        return null
    }
    /** Points in the window plus one on each side, so lines run to the chart edge. */
    @Synchronized fun window(from: Long, to: Long): List<Pair<Long, Double>> {
        val out = ArrayList<Pair<Long, Double>>(); var before: Pair<Long, Double>? = null
        for (i in n downTo 1) {
            val j = Math.floorMod(head - i, t.size); val p = t[j] to v[j]
            if (p.first < from) before = p else { before?.let { out += it }; before = null; out += p; if (p.first > to) break }
        }
        return out
    }
    @Synchronized fun rate(now: Long, spanMs: Long = 5000): Double {
        var c = 0
        for (i in 1..n) { val j = Math.floorMod(head - i, t.size); if (now - t[j] > spanMs) break; if (!v[j].isNaN()) c++ }
        return c * 1000.0 / spanMs
    }
}

class LiveStore {
    private val series = java.util.concurrent.ConcurrentHashMap<String, Series>()
    fun series(key: String): Series? = series[key]
    fun add(s: Sample) = series.getOrPut(s.key) { Series() }.add(s.elapsed, s.value)
    fun gap(now: Long) = series.values.forEach { it.add(now, Double.NaN) }
    fun clear() = series.clear()
}
