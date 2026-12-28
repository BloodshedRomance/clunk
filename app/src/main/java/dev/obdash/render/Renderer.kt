package dev.obdash.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import dev.obdash.data.Kind
import dev.obdash.data.Widget
import dev.obdash.obd.LiveStore
import dev.obdash.obd.Pace
import dev.obdash.obd.Sensor
import dev.obdash.obd.Units
import kotlin.math.cos
import kotlin.math.sin

object Colors {
    enum class Look(val label: String, val dark: Boolean, internal val c: List<Long>) {
        DARK("Dark", true, listOf(0xFF101010, 0xFF191919, 0xFF2E2E2E, 0xFFEFEFEF, 0xFF9C9C9C, 0xFF338CED, 0xFFE76624, 0xFF00A888, 0xFFFBB315, 0xFF5A5A5A)),
        BLACK("Black", true, listOf(0xFF000000, 0xFF0A0A0A, 0xFF2A2A2A, 0xFFF6F6F6, 0xFFA6A6A6, 0xFF338CED, 0xFFE76624, 0xFF00A888, 0xFFFBB315, 0xFF5A5A5A)),
        LIGHT("Light", false, listOf(0xFFF0F0F0, 0xFFFFFFFF, 0xFFDADADA, 0xFF141414, 0xFF565656, 0xFF2A78D6, 0xFFD9531E, 0xFF00826B, 0xFF9A5B00, 0xFFA8A8A8)),
    }
    @Volatile var look = Look.DARK
    private val instead = ThreadLocal<Look?>()
    /** Draws in another look on this thread only, so making a PDF never recolors the screen. */
    fun <T> using(l: Look, f: () -> T): T { val old = instead.get(); instead.set(l); try { return f() } finally { instead.set(old) } }
    private fun at(i: Int) = (instead.get() ?: look).c[i].toInt()
    val PAGE get() = at(0); val TILE get() = at(1); val GRID get() = at(2); val INK get() = at(3); val INK2 get() = at(4)
    val BANK1 get() = at(5); val BANK2 get() = at(6); val THIRD get() = at(7); val WARN get() = at(8); val STALE get() = at(9)
    /** Choices offered in the editor. */
    val choices get() = listOf(BANK1, BANK2, THIRD, 0xFFE24D8B.toInt(), 0xFF9887EF.toInt(), INK)

    /** Bank 1 is always blue and bank 2 always orange, on every chart. */
    fun forSensors(s: List<Sensor>, custom: Int?): List<Int> {
        val used = mutableListOf<Int>()
        s.forEachIndexed { i, x ->
            val bank = when { "B1" in x.short -> BANK1; "B2" in x.short -> BANK2; else -> THIRD }
            used += if (i == 0 && custom != null) custom else (listOf(bank) + listOf(THIRD, BANK1, BANK2)).firstOrNull { it !in used } ?: INK
        }
        return used
    }
}

/** Where readings come from: the live link or a saved recording. Times are milliseconds on that source's own clock. */
interface Source {
    fun window(key: String, from: Long, to: Long): List<Pair<Long, Double>>
    fun at(key: String, time: Long): Pair<Long, Double>?
}

class LiveSource(private val s: LiveStore) : Source {
    override fun window(key: String, from: Long, to: Long) = s.series(key)?.window(from, to) ?: emptyList()
    override fun at(key: String, time: Long) = s.series(key)?.lastValue()
}

/**
 * One moment to draw. Every chart shares [now], so their time axes always line up.
 * [cursor] is set in replay; [spanMs] overrides each chart's own window there.
 */
class Frame(
    val source: Source, val now: Long, val catalog: Map<String, Sensor>, val connected: Boolean,
    val supported: Set<Int>? = null, val cursor: Long? = null, val spanMs: Long? = null,
    /** Replaces the current value next to each name, for reports that cover a whole recording. */
    val summary: ((Sensor) -> String)? = null,
)

/** The marks around a dial, at round numbers in the unit shown. */
class Marks(val all: List<Mark>) {
    class Mark(val at: Double, val label: String?)
    companion object {
        /** Null where round numbers make no sense, such as L/100km, which runs to infinity. */
        fun of(lo: Double, hi: Double, most: Int): Marks? {
            if (!lo.isFinite() || !hi.isFinite() || hi <= lo) return null
            val raw = (hi - lo) / most; val p = Math.pow(10.0, Math.floor(Math.log10(raw))); val k = listOf(1, 2, 5, 10).first { raw <= it * p * 1.0001 }; val step = k * p
            val fine = if (k == 2) 4 else 5; val small = step / fine; val eps = small * 1e-6
            val from = Math.ceil((lo - eps) / small).toLong(); val to = Math.floor((hi + eps) / small).toLong()
            val thousands = hi >= 3000 && step >= 1000 // Engine speed reads 0 to 6, as on any tachometer.
            return Marks((from..to).map { i -> Mark(i * small, if (Math.floorMod(i, fine.toLong()) != 0L) null else (i * small / if (thousands) 1000 else 1).let { v -> Units.format(v, if (step < 1) 1 else 0) }) })
        }
    }
}

/** Draws widgets with a plain Canvas so the phone and the car screen show exactly the same thing. */
class Renderer(private val dp: Float) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL); fontFeatureSettings = "tnum" }
    private val bold: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val plain: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val path = Path()

    companion object {
        fun staleAfter(s: Sensor) = if (s.pace == Pace.SLOW) 7000L else 3000L
        fun age(ms: Long): String { val s = ms / 1000; return if (s < 60) "${s}s ago" else if (s < 3600) "${s / 60}m ago" else "${s / 3600}h ago" }
    }

    fun draw(c: Canvas, r: RectF, w: Widget, f: Frame) {
        p.style = Paint.Style.FILL; p.color = Colors.TILE; c.drawRoundRect(r, 10 * dp, 10 * dp, p)
        val ss = w.sensors.mapNotNull { f.catalog[it] }
        if (ss.isEmpty()) { fit(c, "Sensor not available", r.centerX(), r.centerY(), r.width() * .9f, 14 * dp, Colors.INK2, Paint.Align.CENTER); return }
        when (w.kind) { Kind.DIGITAL -> digital(c, r, w, ss[0], f); Kind.GAUGE -> gauge(c, r, w, ss[0], f); Kind.CHART -> chart(c, r, w, ss, f) }
    }

    /** What to show for a sensor right now, and why, if it is not a fresh number. */
    private class Shown(val value: Double?, val stale: Boolean, val note: String?)

    private fun shown(s: Sensor, f: Frame): Shown {
        val r = f.source.at(s.key, f.cursor ?: f.now)
        if (r == null) return Shown(null, true, if (f.cursor != null) "No data here" else if (f.supported != null && !s.availableOn(f.supported, f.catalog)) "Not supported" else "No data yet")
        if (f.cursor != null) return Shown(r.second, false, null)
        val age = f.now - r.first
        return if (!f.connected || age > staleAfter(s)) Shown(r.second, true, age(age)) else Shown(r.second, false, null)
    }

    private fun label(w: Widget, s: Sensor) = w.title?.takeIf { it.isNotBlank() } ?: s.short
    private fun num(w: Widget, s: Sensor, v: Double): String {
        val u = w.shown(s)
        val d = w.decimals ?: Units.digits(s, u)
        return Units.format(Units.convert(v, s.unit, u), d)
    }

    private fun header(c: Canvas, r: RectF, w: Widget, s: Sensor, sh: Shown, warn: Boolean, size: Float) {
        val pad = 8 * dp; val y = r.top + pad + size * .8f
        // The sensor's own label always stays visible, even under a custom title.
        val name = label(w, s).let { if (it == s.short || w.kind == Kind.CHART) it else "$it · ${s.short}" }
        val right = when { warn -> "⚠"; sh.stale && sh.value != null -> sh.note; else -> null }
        // The name gets its space first; the note is smaller and takes what is left. A bank label must never be cut to fit a note.
        val nw = fit(c, name, r.left + pad, y, r.width() - 2 * pad - (if (warn) size * 1.3f else 0f), size, Colors.INK2, Paint.Align.LEFT)
        right?.let { fit(c, it, r.right - pad, y, r.width() - 2 * pad - nw - 4 * dp, if (warn) size else size * .72f, Colors.WARN, Paint.Align.RIGHT) }
    }

    private fun digital(c: Canvas, r: RectF, w: Widget, s: Sensor, f: Frame) {
        val sh = shown(s, f); val warn = sh.value != null && !sh.stale && w.warns(sh.value)
        val hs = (r.height() * .19f).coerceIn(11 * dp, 18 * dp)
        header(c, r, w, s, sh, warn, hs)
        val cy = r.top + 8 * dp + hs + (r.height() - 8 * dp - hs) / 2
        if (sh.value == null) {
            fit(c, "—", r.centerX(), cy, r.width(), r.height() * .3f, Colors.INK2, Paint.Align.CENTER)
            fit(c, sh.note!!, r.centerX(), r.bottom - 7 * dp, r.width() - 12 * dp, hs * .85f, Colors.INK2, Paint.Align.CENTER); return
        }
        val u = w.shown(s); val size = r.height() * .44f
        text.typeface = bold; text.textSize = size; val t = num(w, s, sh.value); val us = size * .42f
        text.textSize = us; val uw = text.measureText(u) + 4 * dp
        val max = r.width() - 16 * dp - uw
        // Size for the widest value this widget can show, so digits do not resize as they change.
        text.textSize = size; val widest = listOf(num(w, s, w.low(s)), num(w, s, w.high(s)), t).maxOf { text.measureText(it) }
        val k = minOf(1f, max / widest); text.textSize = size * k; val tw = text.measureText(t)
        val x = r.centerX() - (tw + uw) / 2; val y = cy + size * k * .34f
        text.color = if (sh.stale) Colors.INK2 else if (warn) Colors.WARN else Colors.INK; text.textAlign = Paint.Align.LEFT; c.drawText(t, x, y, text)
        text.typeface = plain; text.textSize = us; text.color = Colors.INK2; c.drawText(u, x + tw + 4 * dp, y, text)
        if (warn) border(c, r)
        w.color?.let { p.style = Paint.Style.FILL; p.color = it; c.drawRoundRect(r.left + 8 * dp, r.bottom - 6 * dp, r.right - 8 * dp, r.bottom - 3 * dp, 2 * dp, 2 * dp, p) }
    }

    private fun border(c: Canvas, r: RectF) { p.style = Paint.Style.STROKE; p.strokeWidth = 2 * dp; p.color = Colors.WARN; c.drawRoundRect(r.left + dp, r.top + dp, r.right - dp, r.bottom - dp, 9 * dp, 9 * dp, p) }

    private fun gauge(c: Canvas, r: RectF, w: Widget, s: Sensor, f: Frame) {
        val sh = shown(s, f); val warn = sh.value != null && !sh.stale && w.warns(sh.value)
        val hs = (r.height() * .09f).coerceIn(11 * dp, 18 * dp)
        header(c, r, w, s, sh, warn, hs)
        val top = r.top + 12 * dp + hs; val h = r.bottom - 8 * dp - top
        val rad = minOf((r.width() - 28 * dp) / 2, h / 1.72f); val th = (rad * .13f).coerceAtLeast(5 * dp)
        val cx = r.centerX(); val cy = top + rad + th * .2f + (h - rad * 1.72f) / 2
        val o = RectF(cx - rad + th / 2, cy - rad + th / 2, cx + rad - th / 2, cy + rad - th / 2)
        val lo = w.low(s); val hi = w.high(s); val start = 150f; val sweep = 240f
        fun ang(v: Double) = ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat() * sweep
        p.style = Paint.Style.STROKE; p.strokeWidth = th; p.strokeCap = Paint.Cap.BUTT; p.color = Colors.GRID; c.drawArc(o, start, sweep, false, p)
        // Warning zones as a thin band just inside the track.
        val z = RectF(o).apply { inset(th * .85f, th * .85f) }; p.strokeWidth = 3 * dp; p.color = Colors.WARN
        w.warnHigh?.let { if (it < hi) c.drawArc(z, start + ang(it), sweep - ang(it), false, p) }
        w.warnLow?.let { if (it > lo) c.drawArc(z, start, ang(it), false, p) }
        val u = w.shown(s)
        // A dial big enough to read gets marks and numbers all the way around; a small one only its two ends.
        val marks = if (rad >= 62 * dp) Marks.of(Units.convert(lo, s.unit, u), Units.convert(hi, s.unit, u), if (rad >= 100 * dp) 8 else 6) else null
        val ls = (rad * .115f).coerceIn(9 * dp, 17 * dp)
        if (marks != null) for (m in marks.all) {
            val a = Math.toRadians((start + ang(Units.back(m.at, s.unit, u))).toDouble()); val cs = cos(a).toFloat(); val sn = sin(a).toFloat(); val out = rad - th * 1.25f; val len = if (m.label != null) th * .55f else th * .3f
            p.strokeWidth = (if (m.label != null) 2 else 1) * dp; p.color = if (m.label != null) Colors.INK2 else Colors.STALE; c.drawLine(cx + out * cs, cy + out * sn, cx + (out - len) * cs, cy + (out - len) * sn, p)
            m.label?.let { val d = out - th * .55f - ls * .95f; fit(c, it, cx + d * cs, cy + d * sn + ls * .35f, rad * .4f, ls, Colors.INK2, Paint.Align.CENTER) }
        } else for ((v, a) in listOf(lo to 150.0, hi to 30.0)) {
            val rr = rad - th * 2.2f; val x = cx + rr * cos(Math.toRadians(a)).toFloat(); val y = cy + rr * sin(Math.toRadians(a)).toFloat() + hs * 1.1f
            fit(c, num(w, s, v), x, y, rad * .6f, hs * .85f, Colors.INK2, if (v == lo) Paint.Align.LEFT else Paint.Align.RIGHT)
        }
        if (sh.value == null) {
            fit(c, "—", cx, cy, rad, rad * .5f, Colors.INK2, Paint.Align.CENTER)
            fit(c, sh.note!!, cx, cy + rad * .3f, rad * 1.3f, hs, Colors.INK2, Paint.Align.CENTER); return
        }
        p.strokeWidth = th; p.color = if (sh.stale) Colors.STALE else if (warn) Colors.WARN else w.color ?: Colors.forSensors(listOf(s), null)[0]
        // Trims and other signed values fill from zero, not from the left end.
        val zero = if (lo < 0 && hi > 0 && (s.unit == "%" || s.key == "calc.boost")) ang(0.0) else 0f; val a = ang(sh.value)
        c.drawArc(o, start + minOf(a, zero), maxOf(Math.abs(a - zero), .8f), false, p)
        if (marks != null) { val n = Math.toRadians((start + a).toDouble()); val cs = cos(n).toFloat(); val sn = sin(n).toFloat(); p.strokeWidth = 4 * dp; p.strokeCap = Paint.Cap.ROUND; p.color = if (sh.stale) Colors.STALE else Colors.INK
            c.drawLine(cx + (rad - th * 1.5f) * cs, cy + (rad - th * 1.5f) * sn, cx + (rad + 1 * dp) * cs, cy + (rad + 1 * dp) * sn, p); p.strokeCap = Paint.Cap.BUTT }
        text.typeface = bold; text.textAlign = Paint.Align.CENTER; text.textSize = rad * .5f
        val widest = maxOf(text.measureText(num(w, s, hi)), text.measureText(num(w, s, sh.value))); text.textSize *= minOf(1f, (if (marks != null) (rad - th * 1.8f - ls * 1.6f) * 1.75f else (rad - th * 1.6f) * 1.7f) / widest)
        text.color = if (sh.stale) Colors.INK2 else if (warn) Colors.WARN else Colors.INK; c.drawText(num(w, s, sh.value), cx, cy + rad * .14f, text); text.typeface = plain
        fit(c, u, cx, cy + rad * .42f, rad, rad * .2f, Colors.INK2, Paint.Align.CENTER)
        if (warn) border(c, r)
    }

    private fun chart(c: Canvas, r: RectF, own: Widget, all: List<Sensor>, f: Frame) {
        // One axis: only sensors that share the first one's unit are drawn together.
        val ss = all.filter { it.unit == all[0].unit }.take(3); val s0 = ss[0]; val u = own.shown(s0); val w = own.copy(unit = u)
        val pad = 8 * dp; val fs = (r.height() * .085f).coerceIn(10 * dp, 14 * dp); val colors = Colors.forSensors(ss, w.color)
        val lo = w.low(s0); val hi = w.high(s0)
        var x = r.left + pad; val ty = r.top + pad + fs * .8f; val span = f.spanMs ?: (w.seconds * 1000L)
        var warned = false
        w.title?.takeIf { it.isNotBlank() }?.let { x += fit(c, it, x, ty, r.width() * .3f, fs, Colors.INK2, Paint.Align.LEFT) + 10 * dp }
        val each = (r.right - pad - x) / ss.size
        ss.forEachIndexed { i, s ->
            val sh = f.summary?.let { Shown(null, false, it(s)) } ?: shown(s, f); val warn = sh.value != null && !sh.stale && w.warns(sh.value); warned = warned || warn
            p.style = Paint.Style.FILL; p.color = colors[i]; c.drawCircle(x + 4 * dp, ty - fs * .35f, 4 * dp, p)
            val v = if (sh.value == null) sh.note!! else num(w, s, sh.value) + " " + u
            val lw = fit(c, s.short, x + 12 * dp, ty, each * .5f, fs, Colors.INK2, Paint.Align.LEFT)
            val vw = fit(c, (if (warn) "⚠ " else "") + v, x + 17 * dp + lw, ty, each - 22 * dp - lw, fs, if (warn) Colors.WARN else if (sh.stale) Colors.INK2 else Colors.INK, Paint.Align.LEFT)
            if (sh.stale && sh.value != null) fit(c, sh.note!!, x + 22 * dp + lw + vw, ty, each - 24 * dp - lw - vw, fs * .85f, Colors.WARN, Paint.Align.LEFT)
            x += each
        }
        text.textSize = fs * .85f
        // Same margin on every chart, so the same moment sits at the same place on all of them.
        val lw = maxOf(text.measureText("-00.0"), text.measureText(num(w, s0, lo)), text.measureText(num(w, s0, hi))) + 5 * dp
        val b = RectF(r.left + pad + lw, r.top + pad + fs * 1.5f, r.right - pad, r.bottom - pad - fs * 1.1f)
        if (b.height() < 12 * dp || b.width() < 20 * dp) return
        fun y(v: Double) = (b.bottom - ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0) * b.height()).toFloat()
        val to = f.now; val from = to - span; fun tx(t: Long) = b.left + (t - from).toFloat() / span * b.width()
        p.strokeCap = Paint.Cap.ROUND; p.style = Paint.Style.STROKE; p.strokeWidth = dp; p.color = Colors.GRID
        val steps = if (b.height() > 70 * dp) 4 else 2
        for (i in 0..steps) {
            val v = lo + (hi - lo) * i / steps; c.drawLine(b.left, y(v), b.right, y(v), p)
            val skip = steps == 4 && b.height() < 110 * dp && i % 2 == 1
            if (!skip) label(c, if (hi - lo <= 2 && w.decimals == null && u == s0.unit) Units.format(v, 2) else num(w, s0, v), b.left - 4 * dp, y(v) + fs * .3f, fs * .85f, Paint.Align.RIGHT)
        }
        for (v in listOfNotNull(w.warnLow, w.warnHigh)) if (v > lo && v < hi) { p.color = Colors.WARN; c.drawLine(b.left, y(v), b.right, y(v), p) }
        val sec = span / 1000
        if (f.cursor == null) { label(c, "-${sec}s", b.left, r.bottom - pad * .7f, fs * .85f, Paint.Align.LEFT); label(c, "now", b.right, r.bottom - pad * .7f, fs * .85f, Paint.Align.RIGHT) }
        else { label(c, clock(from), b.left, r.bottom - pad * .7f, fs * .85f, Paint.Align.LEFT); label(c, clock(to), b.right, r.bottom - pad * .7f, fs * .85f, Paint.Align.RIGHT) }
        c.save(); c.clipRect(b.left, b.top - 2 * dp, b.right, b.bottom + 2 * dp)
        ss.forEachIndexed { i, s ->
            val pts = f.source.window(s.key, from, to); path.rewind(); var prev: Pair<Long, Double>? = null; var alone = false
            val gap = staleAfter(s); p.color = colors[i]
            fun dot(q: Pair<Long, Double>) { p.style = Paint.Style.FILL; c.drawCircle(tx(q.first), y(q.second), 1.5f * dp, p) }
            for (q in pts) {
                if (q.second.isNaN()) { if (alone) prev?.let(::dot); prev = null; alone = false; continue }
                val o = prev
                if (o == null || q.first - o.first > gap) { if (alone && o != null) dot(o); path.moveTo(tx(q.first), y(q.second)); alone = true } else { path.lineTo(tx(q.first), y(q.second)); alone = false }
                prev = q
            }
            if (alone) prev?.let(::dot)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2 * dp; p.strokeJoin = Paint.Join.ROUND; c.drawPath(path, p)
        }
        f.cursor?.let { p.strokeWidth = dp; p.color = Colors.INK; c.drawLine(tx(it), b.top, tx(it), b.bottom, p) }
        c.restore()
        if (warned) border(c, r)
    }

    private fun clock(ms: Long): String { val s = maxOf(0, ms) / 1000; return "%d:%02d".format(s / 60, s % 60) }

    private fun label(c: Canvas, s: String, x: Float, y: Float, size: Float, a: Paint.Align) { text.typeface = plain; text.textSize = size; text.color = Colors.INK2; text.textAlign = a; c.drawText(s, x, y, text) }

    /** Draws text shrunk (then cut) to fit, and returns the width used. */
    private fun fit(c: Canvas, s: String, x: Float, y: Float, max: Float, size: Float, color: Int, a: Paint.Align): Float {
        if (max <= 0) return 0f
        text.typeface = plain; text.textSize = size; var m = text.measureText(s); var t = s
        if (m > max) { text.textSize = maxOf(size * max / m, size * .72f); m = text.measureText(t)
            while (m > max && t.length > 1) { t = t.dropLast(2) + "…"; if (t.length <= 1) break; m = text.measureText(t); if (t.length < 3) break } }
        text.color = color; text.textAlign = a; c.drawText(t, x, y, text); return m
    }
}

/** Lays a dashboard's widgets out in [area] and draws them. */
fun drawPage(c: Canvas, area: RectF, ws: List<Widget>, land: Boolean, r: Renderer, f: Frame, gap: Float) {
    for (w in ws) cellRect(area, w.cell(land), land, gap)?.let { r.draw(c, it, w, f) }
}

fun cellRect(a: RectF, k: dev.obdash.data.Cell, land: Boolean, gap: Float): RectF? {
    if (k.x < 0) return null
    val cw = a.width() / dev.obdash.data.Grid.cols(land); val ch = a.height() / dev.obdash.data.Grid.rows(land)
    return RectF(a.left + k.x * cw + gap, a.top + k.y * ch + gap, a.left + (k.x + k.w) * cw - gap, a.top + (k.y + k.h) * ch - gap)
}
