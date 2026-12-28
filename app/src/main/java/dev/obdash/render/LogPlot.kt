package dev.obdash.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.obdash.data.Session
import dev.obdash.obd.Sensor
import dev.obdash.obd.Units
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** One sensor of a recording. [breakMs] is how long a silence may last before the line is broken instead of drawn across. */
class Track(val sensor: Sensor, private val t: LongArray, private val v: DoubleArray, private val drops: LongArray) {
    val size get() = t.size; val first get() = t.first(); val last get() = t.last()
    val min = v.min(); val max = v.max()
    val breakMs: Long = run { val g = LongArray(maxOf(0, t.size - 1)) { t[it + 1] - t[it] }.also { it.sort() }; maxOf(Renderer.staleAfter(sensor), if (g.isEmpty()) 0 else g[g.size / 2] * 4) }

    /** The last reading at or before [x], or -1. */
    private fun index(x: Long): Int { val i = t.binarySearch(x); return if (i >= 0) i else -i - 2 }
    private fun dropped(a: Long, b: Long): Boolean { val i = drops.binarySearch(a); val n = if (i >= 0) i + 1 else -i - 1; return n < drops.size && drops[n] <= b }

    /** What the sensor read at that moment, or null where nothing was being received. */
    fun at(x: Long): Double? { val i = index(x); return if (i < 0 || x - t[i] > breakMs || dropped(t[i], x)) null else v[i] }

    /** Lowest and highest reading between two moments. */
    fun range(from: Long, to: Long): Pair<Double, Double>? { var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        for (i in maxOf(0, index(from - 1) + 1)..index(to)) { lo = minOf(lo, v[i]); hi = maxOf(hi, v[i]) }; return if (lo > hi) null else lo to hi }

    /**
     * The readings to draw across [cols] columns, plus one beyond each edge. With more readings than columns only the first, lowest,
     * highest and last of each column are kept, so a long trip draws fast and no spike disappears. Calls [line] with null where the line breaks.
     */
    fun trace(from: Long, to: Long, cols: Int, line: (Long?, Double) -> Unit) {
        val a = maxOf(0, index(from)); val b = minOf(t.size - 1, index(to) + 1); if (b < a) return
        val step = maxOf(1L, (to - from) / maxOf(1, cols)); val thin = b - a > cols * 4L; var i = a
        while (i <= b) {
            // Judged by the readings next to each other in the recording, not by the ones kept here.
            if (i > a && (t[i] - t[i - 1] > breakMs || dropped(t[i - 1], t[i]))) line(null, 0.0)
            if (!thin) { line(t[i], v[i]); i++; continue }
            val col = Math.floorDiv(t[i] - from, step); var lo = i; var hi = i; val s = i; var e = i
            while (e + 1 <= b && Math.floorDiv(t[e + 1] - from, step) == col && t[e + 1] - t[e] <= breakMs && !dropped(t[e], t[e + 1])) { e++; if (v[e] < v[lo]) lo = e; if (v[e] > v[hi]) hi = e }
            for (k in sortedSetOf(s, lo, hi, e)) line(t[k], v[k]); i = e + 1
        }
    }
}

class LogData(val session: Session, val tracks: List<Track>, val length: Long) {
    private val byKey = tracks.associateBy { it.sensor.key }
    /** Sensors measured the same way share a scale, so bank 1 and bank 2 can be compared by eye. It covers the whole recording and does not move while zooming. */
    private val scales: Map<String, Pair<Double, Double>> = tracks.groupBy { Triple(it.sensor.unit, it.sensor.min, it.sensor.max) }.values.flatMap { l -> val lo = l.minOf { it.min }; val hi = l.maxOf { it.max }
        // A steady sensor should look steady: its scale covers at least a sixth of what the sensor can read.
        val pad = maxOf(0.0, (l[0].sensor.max - l[0].sensor.min) / 6 - (hi - lo)) / 2; val floor = if (lo >= 0) 0.0 else -Double.MAX_VALUE; val s = nice(maxOf(floor, lo - pad), hi + pad); l.map { it.sensor.key to s } }.toMap()
    fun track(key: String) = byKey[key]
    fun scale(key: String) = scales.getValue(key)

    companion object {
        fun step(span: Double): Double { val p = 10.0.pow(floor(log10(span))); return listOf(1.0, 2.0, 5.0, 10.0).first { it * p >= span * 0.999 } * p }
        /** Round limits around the readings, always leaving some height. */
        fun nice(lo: Double, hi: Double): Pair<Double, Double> { val s = step(maxOf(hi - lo, 1e-3, Math.abs(hi) * 0.02) / 4); return floor(lo / s + 1e-9) * s to maxOf(Math.ceil(hi / s - 1e-9), floor(lo / s + 1e-9) + 1) * s }
        private val times = longArrayOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200)
        fun timeStep(span: Long, most: Int) = (times.firstOrNull { span / (it * 1000) <= most } ?: 14400) * 1000
        fun clock(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
    }
}

/** Every chosen sensor over the same stretch of time, each on its own scale. The one in [focus] also shows that scale. */
class LogPlot(private val dp: Float) {
    companion object { const val MAX_LINES = 8
        private val dark = listOf(0xFF338CED, 0xFFE76624, 0xFF00A888, 0xFFD28E05, 0xFFE24D8B, 0xFF0AAC23, 0xFF9887EF, 0xFFEB6263).map { it.toInt() }
        private val light = listOf(0xFF257DE0, 0xFFF47230, 0xFF00B894, 0xFFF2A600, 0xFFEE7FAC, 0xFF008A17, 0xFF6A4CE2, 0xFFEC4647).map { it.toInt() }
        fun color(slot: Int) = (if (Colors.look.dark) dark else light)[slot] }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val path = Path()
    fun area(w: Float, h: Float) = RectF(46 * dp, 10 * dp, w - 10 * dp, h - 22 * dp)
    fun timeAt(x: Float, a: RectF, from: Long, to: Long) = from + ((x - a.left) / a.width() * (to - from)).toLong()

    /** [lines] pairs each sensor with its color slot. */
    fun draw(c: Canvas, w: Float, h: Float, d: LogData, lines: List<Pair<String, Int>>, focus: String?, from: Long, to: Long, cursor: Long) {
        val a = area(w, h); c.drawColor(Colors.TILE)
        fun x(t: Long) = a.left + (t - from).toFloat() / (to - from) * a.width()
        p.style = Paint.Style.STROKE; p.strokeWidth = dp; p.color = Colors.GRID
        for (i in 0..4) { val y = a.top + a.height() * i / 4; c.drawLine(a.left, y, a.right, y, p) }
        val step = LogData.timeStep(to - from, maxOf(2, (a.width() / (64 * dp)).toInt())); val marks = generateSequence(Math.floorDiv(from + step - 1, step) * step) { it + step }.takeWhile { it <= to }.toList()
        marks.forEach { c.drawLine(x(it), a.top, x(it), a.bottom, p) }
        p.style = Paint.Style.FILL; p.textSize = 11 * dp; p.color = Colors.INK2; p.textAlign = Paint.Align.CENTER
        marks.forEach { t -> val s = LogData.clock(t); val half = p.measureText(s) / 2; c.drawText(s, x(t).coerceIn(half, w - half), h - 6 * dp, p) }
        focus?.let(d::track)?.let { f -> val (lo, hi) = d.scale(f.sensor.key); val each = (hi - lo) / 4; val dec = if (each >= 10 || each % 1.0 == 0.0) 0 else if (each >= 0.1) 1 else 2
            p.textAlign = Paint.Align.RIGHT; for (i in 0..4) c.drawText(Units.format(hi - each * i, if (each * 10 % 1.0 > 1e-6 && dec == 1) 2 else dec), a.left - 5 * dp, a.top + a.height() * i / 4 + 4 * dp, p) }
        c.save(); c.clipRect(a)
        // The one in focus last, so nothing covers it.
        for ((k, slot) in lines.sortedBy { it.first == focus }) { val tr = d.track(k) ?: continue; val (lo, hi) = d.scale(k)
            fun y(v: Double) = (a.bottom - (v - lo) / (hi - lo) * a.height()).toFloat()
            path.rewind(); var pen = false; p.color = color(slot); var alone: Pair<Float, Float>? = null
            fun dot() { alone?.let { p.style = Paint.Style.FILL; c.drawCircle(it.first, it.second, 2 * dp, p) }; alone = null }
            tr.trace(from, to, a.width().toInt()) { t, v -> if (t == null) { dot(); pen = false } else { val px = x(t); val py = y(v); if (pen) { path.lineTo(px, py); alone = null } else { path.moveTo(px, py); alone = px to py }; pen = true } }
            dot(); p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND; p.strokeWidth = (if (k == focus) 3f else 1.75f) * dp; c.drawPath(path, p)
        }
        c.restore()
        if (cursor in from..to) { val cx = x(cursor); p.style = Paint.Style.STROKE; p.strokeWidth = dp; p.color = Colors.INK; c.drawLine(cx, a.top, cx, a.bottom, p); p.style = Paint.Style.FILL
            for ((k, slot) in lines) { val v = d.track(k)?.at(cursor) ?: continue; val (lo, hi) = d.scale(k); val y = (a.bottom - (v - lo) / (hi - lo) * a.height()).toFloat()
                p.color = Colors.TILE; c.drawCircle(cx, y, 6 * dp, p); p.color = color(slot); c.drawCircle(cx, y, 4 * dp, p) } }
    }
}
