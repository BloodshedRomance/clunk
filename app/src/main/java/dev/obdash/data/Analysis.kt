package dev.obdash.data

/** Arithmetic behind reports. Works only on readings that exist; nothing is interpolated. */
object Analysis {
    data class Stat(val min: Double, val mean: Double, val max: Double, val n: Int, val perSecond: Double)
    /** One square of a map: the average of [n] readings. */
    data class Bin(val mean: Double, val n: Int)
    class Map2(val x0: Double, val xStep: Double, val y0: Double, val yStep: Double, val rows: List<List<Bin?>>)

    fun stat(l: List<Pair<Long, Double>>): Stat? { if (l.isEmpty()) return null
        // Rate over the time it was actually being read, so a long disconnect does not make it look slow.
        val busy = l.zipWithNext { a, b -> b.first - a.first }.filter { it < 10_000 }.let { it.sum() to it.size }
        return Stat(l.minOf { it.second }, l.sumOf { it.second } / l.size, l.maxOf { it.second }, l.size, if (busy.first > 0) busy.second * 1000.0 / busy.first else 0.0) }

    /** Matches each [y] with the latest [x] no older than [limit] ms. A [y] with no recent [x] is left out. */
    fun pair(x: List<Pair<Long, Double>>, y: List<Pair<Long, Double>>, limit: Long): List<Triple<Long, Double, Double>> { var i = -1
        return y.mapNotNull { (t, v) -> while (i + 1 < x.size && x[i + 1].first <= t) i++; x.getOrNull(i)?.takeIf { t - it.first <= limit }?.let { Triple(t, it.second, v) } } }

    /** Averages [v] over squares of [x] (columns) and [y] (rows, lowest first). Squares with under [least] readings stay empty. */
    fun map(x: List<Pair<Long, Double>>, y: List<Pair<Long, Double>>, v: List<Pair<Long, Double>>, xStep: Double, yStep: Double, limit: Long = 1500, least: Int = 5): Map2? {
        val xs = pair(x, v, limit).associate { it.first to it.second }; val all = pair(y, v, limit).mapNotNull { (t, yy, vv) -> xs[t]?.let { Triple(it, yy, vv) } }
        val g = all.groupBy { Math.floor(it.first / xStep).toInt() to Math.floor(it.second / yStep).toInt() }.filterValues { it.size >= least }
        if (g.isEmpty()) return null
        val cx = g.keys.minOf { it.first }..g.keys.maxOf { it.first }; val cy = g.keys.minOf { it.second }..g.keys.maxOf { it.second }
        return Map2(cx.first * xStep, xStep, cy.first * yStep, yStep, cy.map { r -> cx.map { c -> g[c to r]?.let { l -> Bin(l.sumOf { it.third } / l.size, l.size) } } })
    }
}
