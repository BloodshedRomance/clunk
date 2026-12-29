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
        DARK("Dark", true, listOf(0xFF101010, 0xFF191919, 0xFF2E2E2E, 0xFFEFEFEF, 0xFF9C9C9C, 0xFF1AA0E0, 0xFFF26A0E, 0xFF00A888, 0xFFFBB315, 0xFF5A5A5A)),
        BLACK("Black", true, listOf(0xFF000000, 0xFF0A0A0A, 0xFF2A2A2A, 0xFFF6F6F6, 0xFFA6A6A6, 0xFF1AA0E0, 0xFFF26A0E, 0xFF00A888, 0xFFFBB315, 0xFF5A5A5A)),
        LIGHT("Light", false, listOf(0xFFF0F0F0, 0xFFFFFFFF, 0xFFDADADA, 0xFF141414, 0xFF565656, 0xFF2A78D6, 0xFFD9531E, 0xFF00826B, 0xFF9A5B00, 0xFFA8A8A8)),
    }
    /** The colors of the readings, on any background: the main one, the second one and a spare, for dark and for light. With [red], warnings are red, as amber would not stand out. */
    enum class Theme(val label: String, internal val dark: List<Long>, internal val light: List<Long>, internal val red: Boolean = false) {
        SIGNATURE("Signature", listOf(0xFF19A9E5, 0xFFFF7500, 0xFF00A888), listOf(0xFF2A78D6, 0xFFD9531E, 0xFF00826B)),
        /** As released up to 0.3.3: green, with blue and orange kept for the two banks. */
        ORIGINAL("Original", listOf(0xFF338CED, 0xFFE76624, 0xFF00A888), listOf(0xFF2A78D6, 0xFFD9531E, 0xFF00826B)),
        LAGOON("Lagoon", listOf(0xFF18D5B1, 0xFFFFF176, 0xFF8C7BE8), listOf(0xFF008C80, 0xFFA87F00, 0xFF6A4CE2), true),
        EMBER("Ember", listOf(0xFFFFBF24, 0xFFFF7500, 0xFF1AA0E0), listOf(0xFFBF8200, 0xFFB5370A, 0xFF2A78D6), true),
        GLACIER("Glacier", listOf(0xFFF5F7FA, 0xFF009DFF, 0xFF00A888), listOf(0xFF37424D, 0xFF1E7FE0, 0xFF00826B)),
        AFTER_HOURS("After Hours", listOf(0xFFA78BFA, 0xFFFF80AB, 0xFF1AA0E0), listOf(0xFF6A4CE2, 0xFFD23B7F, 0xFF2A78D6)),
        RALLY("Rally", listOf(0xFFACF542, 0xFF00E5C0, 0xFF8C7BE8), listOf(0xFF6A9A00, 0xFF00767F, 0xFF6A4CE2)),
        /** Also tints the text, so nothing on a dark screen is white. */
        NIGHT("Night amber", listOf(0xFFD28A00, 0xFFB0452F, 0xFF7F9A3A), listOf(0xFFB06F00, 0xFF8E2F1C, 0xFF5E7F2A), true),
        MONO("Monochrome", listOf(0xFFDADADA, 0xFF7C7C7C, 0xFFA8A8A8), listOf(0xFF2E2E2E, 0xFF8A8A8A, 0xFF5C5C5C)),
        CUSTOM("Custom", listOf(0, 0, 0xFFA8A8A8), listOf(0, 0, 0xFF5C5C5C));
        /** The two colors seen most, to show what a theme looks like. */
        fun main(dark: Boolean) = shade(if (this == ORIGINAL) 2 else 0, dark); fun second(dark: Boolean) = shade(if (this == ORIGINAL) 0 else 1, dark)
        internal fun shade(i: Int, dark: Boolean) = if (this == CUSTOM && i < 2) own[i] else (if (dark) this.dark else light)[i].toInt()
    }
    /** For a theme of one's own. Each is readable on every background. */
    val swatches = listOf(0xFF1AA0E0, 0xFF3F7FE8, 0xFF8C7BE8, 0xFFC05FD0, 0xFFE24D8B, 0xFFE5484D, 0xFFF26A0E, 0xFFC98500, 0xFF7F9A2A, 0xFF2FA048, 0xFF12A89D, 0xFF8A8A8A).map { it.toInt() }
    @Volatile var theme = Theme.SIGNATURE
    @Volatile var own = listOf(swatches[0], swatches[6])
    /** Takes over what is saved in the settings. */
    fun use(p: dev.obdash.data.Prefs) { look = Look.entries.firstOrNull { it.name == p.look } ?: Look.DARK; theme = Theme.entries.firstOrNull { it.name == p.theme } ?: Theme.SIGNATURE; own = listOf(p.main, p.second) }
    @Volatile var look = Look.DARK
    private val instead = ThreadLocal<Look?>()
    /** Draws in another look on this thread only, so making a PDF never recolors the screen. */
    fun <T> using(l: Look, f: () -> T): T { val old = instead.get(); instead.set(l); try { return f() } finally { instead.set(old) } }
    private fun at(i: Int): Int { val l = instead.get() ?: look; val t = theme
        return if (i in 5..7) t.shade(i - 5, l.dark) else if (t == Theme.NIGHT && l.dark && i == 3) 0xFFFFD8A0.toInt() else if (t == Theme.NIGHT && l.dark && i == 4) 0xFFB4925F.toInt() else if (t.red && i == 8) (if (l.dark) 0xFFFF4B45 else 0xFFC62828).toInt() else l.c[i].toInt() }
    val PAGE get() = at(0); val TILE get() = at(1); val GRID get() = at(2); val INK get() = at(3); val INK2 get() = at(4)
    val BANK1 get() = at(5); val BANK2 get() = at(6); val THIRD get() = at(7); val WARN get() = at(8); val STALE get() = at(9)
    /** The app's name keeps its color in every theme. */
    val LOGO get() = (if ((instead.get() ?: look).dark) 0xFFFF7500 else 0xFFD9531E).toInt()
    /** The needle of a classic gauge, readable on dark and light. */
    val NEEDLE = 0xFFE53935.toInt()
    /** Choices offered in the editor. */
    val choices get() = listOf(BANK1, BANK2, THIRD, 0xFFE24D8B.toInt(), 0xFF9887EF.toInt(), INK)

    /** Bank 1 always has the main color and bank 2 the second one, on every chart. */
    fun forSensors(s: List<Sensor>, custom: Int?): List<Int> {
        val used = mutableListOf<Int>()
        s.forEachIndexed { i, x ->
            // Engine speed and throttle, what the driver does, have the second color; everything else has the main one.
            val old = theme == Theme.ORIGINAL; val bank = if (old) (if ("B1" in x.short) BANK1 else if ("B2" in x.short) BANK2 else THIRD) else when { "B1" in x.short -> BANK1; "B2" in x.short || x.key == "010C" || x.key == "0111" -> BANK2; else -> BANK1 }
            used += if (i == 0 && custom != null) custom else (listOf(bank) + (if (old) listOf(THIRD, BANK1, BANK2) else listOf(BANK1, BANK2, THIRD))).firstOrNull { it !in used } ?: INK
        }
        return used
    }
}

/** Where readings come from: the live link or a saved recording. Times are milliseconds on that source's own clock. */
interface Source {
    fun window(key: String, from: Long, to: Long): List<Pair<Long, Double>>
    fun at(key: String, time: Long): Pair<Long, Double>?
    /** What to show for [s] at that time: its last reading, or the average up to then for a sensor that is averaged. */
    fun show(s: Sensor, time: Long): Pair<Long, Double>? { val last = at(s.key, time) ?: return null; if (s.averageMs == 0L) return last
        return s.averaged(window(s.key, last.first - s.averageMs, last.first)).lastOrNull { it.first <= last.first && !it.second.isNaN() } ?: last }
    /** The line to draw for [s], averaged the same way. */
    fun line(s: Sensor, from: Long, to: Long): List<Pair<Long, Double>> = s.averaged(window(s.key, from - s.averageMs, to))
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

/** How every gauge in the app is drawn. */
enum class GaugeStyle(val label: String) { MODERN("Modern"), CLASSIC("Classic");
    companion object { @Volatile var now = MODERN; fun named(s: String) = entries.firstOrNull { it.name == s } ?: MODERN }
}

/** A line of a table: the same reading from each bank, by bank number. 0 is for readings that have no bank. */
class Lines(val name: String, val cells: Map<Int, Sensor>) {
    companion object {
        private val bank = Regex(" B([1-4])(S[1-4])?$")
        fun of(ss: List<Sensor>): List<Lines> = ss.groupBy { s -> bank.find(s.short)?.let { s.short.removeRange(it.range) + (it.groupValues[2].ifEmpty { null }?.let { x -> " $x" } ?: "") } ?: s.short }
            .map { (n, l) -> Lines(n, l.associateBy { bank.find(it.short)?.groupValues?.get(1)?.toInt() ?: 0 }) }
    }
}

/** The marks around a dial, at round numbers in the unit shown. [thousands]: labels count in thousands. */
class Marks(val all: List<Mark>, val thousands: Boolean) {
    class Mark(val at: Double, val label: String?)
    companion object {
        /** Null where round numbers make no sense, such as L/100km, which runs to infinity. */
        fun of(lo: Double, hi: Double, most: Int): Marks? {
            if (!lo.isFinite() || !hi.isFinite() || hi <= lo) return null
            val raw = (hi - lo) / most; val p = Math.pow(10.0, Math.floor(Math.log10(raw))); val k = listOf(1, 2, 5, 10).first { raw <= it * p * 1.0001 }; val step = k * p
            val fine = if (k == 2) 4 else 5; val small = step / fine; val eps = small * 1e-6
            val from = Math.ceil((lo - eps) / small).toLong(); val to = Math.floor((hi + eps) / small).toLong()
            val thousands = hi >= 3000 && step >= 1000 // Engine speed reads 0 to 6, as on any tachometer.
            return Marks((from..to).map { i -> Mark(i * small, if (Math.floorMod(i, fine.toLong()) != 0L) null else (i * small / if (thousands) 1000 else 1).let { v -> Units.format(v, if (step < 1) 1 else 0) }) }, thousands)
        }
    }
}

/** Draws widgets with a plain Canvas so the phone and the car screen show exactly the same thing. */
class Renderer(private val dp: Float, /** Off puts the name inside the dial instead of above it, for the small square tiles in the car. */ private val names: Boolean = true) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL); fontFeatureSettings = "tnum" }
    /** For the big numbers: narrow, so they can be larger. */
    private val bold: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val plain: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val path = Path()

    companion object {
        fun staleAfter(s: Sensor) = when (s.pace) { Pace.RARE -> 15_000L; Pace.SLOW -> 7000L; else -> 3000L }
        fun age(ms: Long): String { val s = ms / 1000; return if (s < 60) "${s}s ago" else if (s < 3600) "${s / 60}m ago" else "${s / 3600}h ago" }
    }

    /** The app's name, standing on [y]. Returns where it ends. */
    fun wordmark(c: Canvas, x: Float, y: Float, size: Float): Float { text.textSkewX = -.2f; val w = fit(c, "CLUNK", x, y, size * 6, size, Colors.LOGO, Paint.Align.LEFT, bold); text.textSkewX = 0f; return x + w }

    fun draw(c: Canvas, r: RectF, w: Widget, f: Frame) {
        p.style = Paint.Style.FILL; p.color = Colors.TILE; c.drawRoundRect(r, 10 * dp, 10 * dp, p)
        val ss = w.sensors.mapNotNull { f.catalog[it] }
        if (ss.isEmpty()) { fit(c, "Sensor not available", r.centerX(), r.centerY(), r.width() * .9f, 14 * dp, Colors.INK2, Paint.Align.CENTER); return }
        when (w.kind) { Kind.DIGITAL -> digital(c, r, w, ss[0], f); Kind.GAUGE -> if (ss.size > 1) double(c, r, w, ss[0], ss[1], f) else gauge(c, r, w, ss[0], f); Kind.CHART -> chart(c, r, w, ss, f); Kind.TABLE -> table(c, r, w, ss, f) }
    }

    /** What to show for a sensor right now, and why, if it is not a fresh number. */
    private class Shown(val value: Double?, val stale: Boolean, val note: String?)

    private fun shown(s: Sensor, f: Frame): Shown {
        val r = f.source.show(s, f.cursor ?: f.now)
        if (r == null) return Shown(null, true, if (f.cursor != null) "No data here" else if (f.supported != null && !s.availableOn(f.supported, f.catalog)) "Not supported" else "No data yet")
        // Slow sensors are read far apart on purpose, so in a recording the last reading stands until the next one.
        if (f.cursor != null) { val old = f.cursor - r.first; return if (old > maxOf(staleAfter(s), if (s.pace == Pace.SLOW || s.pace == Pace.RARE) 30_000L else 0L)) Shown(r.second, true, age(old)) else Shown(r.second, false, null) }
        val age = f.now - r.first
        return if (!f.connected || age > staleAfter(s)) Shown(r.second, true, age(age)) else Shown(r.second, false, null)
    }

    /** The reading in words. Null if the last one is too old to show as current. */
    fun reading(w: Widget, s: Sensor, f: Frame): String? = shown(s, f).let { if (it.stale || it.value == null) null else num(w, s, it.value) + " " + w.shown(s) }
    /** Why there is no fresh number. */
    fun note(s: Sensor, f: Frame): String? = shown(s, f).note

    fun label(w: Widget, s: Sensor) = w.title?.takeIf { it.isNotBlank() } ?: s.short
    private fun num(w: Widget, s: Sensor, v: Double): String {
        val u = w.shown(s)
        val d = w.decimals ?: Units.digits(s, u)
        // Which way a fuel trim goes matters as much as how far.
        return Units.format(Units.convert(v, s.unit, u), d).let { if (s.unit == "%" && s.min < 0 && it.any { c -> c in '1'..'9' } && v > 0) "+$it" else it }
    }

    /** The sensor's own label always stays visible, even under a custom title. */
    private fun name(w: Widget, s: Sensor) = label(w, s).let { if (it == s.short || w.kind == Kind.CHART) it else "$it · ${s.short}" }

    private fun header(c: Canvas, r: RectF, w: Widget, s: Sensor, sh: Shown, warn: Boolean, size: Float, named: Boolean = true) {
        val pad = 8 * dp; val y = r.top + pad + size * .8f
        val name = name(w, s)
        val right = when { warn -> "⚠"; sh.stale && sh.value != null -> sh.note; else -> null }
        // The name gets its space first; the note is smaller and takes what is left. A bank label must never be cut to fit a note.
        val nw = if (!named) 0f else fit(c, name, r.left + pad, y, r.width() - 2 * pad - (if (warn) size * 1.3f else 0f), size, Colors.INK2, Paint.Align.LEFT)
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
        val hs = (r.height() * .09f).coerceIn(11 * dp, 18 * dp); val wide = GaugeStyle.now == GaugeStyle.MODERN && r.width() >= r.height() * 1.7f
        if (GaugeStyle.now == GaugeStyle.MODERN && !wide) {
            // The name sits right above the arc, and the two together in the middle of the tile.
            val head = if (names) hs + 6 * dp else 0f; val room = r.height() - 16 * dp; fun rad(k: Float) = minOf((r.width() - 16 * dp) / 2, (room - head) / k)
            // A large dial has its scale inside, so nothing hangs below the arc.
            val tall = if (Dial(c, w, s, sh, warn, hs, 0f, 0f, rad(1.72f)).large) 1.56f else 1.72f; val rad = rad(tall); val y = r.top + 8 * dp + (room - head - rad * tall) / 2
            if (names) fit(c, (if (warn) "⚠ " else "") + name(w, s), r.centerX(), y + hs * .8f, r.width() - 16 * dp, hs, if (warn) Colors.WARN else Colors.INK2, Paint.Align.CENTER)
            modern(Dial(c, w, s, sh, warn, hs, r.centerX(), y + head + rad, rad)); if (warn) border(c, r); return
        }
        // A bar has its name right beside the number instead.
        header(c, r, w, s, sh, warn, hs, !wide)
        val top = r.top + 12 * dp + hs; val h = r.bottom - 8 * dp - top; val rad = minOf((r.width() - 28 * dp) / 2, h / 1.72f)
        val d = Dial(c, w, s, sh, warn, hs, r.centerX(), top + rad + (h - rad * 1.72f) / 2, rad)
        if (GaugeStyle.now == GaugeStyle.CLASSIC) classic(d) else bar(d, r, r.top + 8 * dp)
        if (warn) border(c, r)
    }

    /** Two sensors in one gauge, like speed around engine speed. The range, unit, color and limits set for it belong to the outer one. */
    private fun double(c: Canvas, r: RectF, w: Widget, s: Sensor, s2: Sensor, f: Frame) {
        val sh = shown(s, f); val sh2 = shown(s2, f); val warn = sh.value != null && !sh.stale && w.warns(sh.value); val hs = (r.height() * .07f).coerceIn(11 * dp, 18 * dp)
        // Speed around engine speed needs no name: mph and rpm say what they are, and the dial gets the room.
        val named = !(w.title.isNullOrBlank() && s.key == "010D" && s2.key == "010C"); header(c, r, w, s, sh, warn, hs, named)
        val top = r.top + if (named) 10 * dp + hs else 8 * dp; val h = r.bottom - 8 * dp - top; val rad = minOf((r.width() - 24 * dp) / 2, h / 1.62f); val cx = r.centerX(); val cy = top + rad + (h - rad * 1.62f) / 2
        val w2 = Widget(w.id, w.kind, listOf(s2.key), w.portrait, w.landscape)
        if (GaugeStyle.now == GaugeStyle.CLASSIC) { combined(c, RectF(r.left, top, r.right, r.bottom - 8 * dp), w, w2, s, s2, sh, sh2, warn, hs); if (warn) border(c, r); return }
        val colors = Colors.forSensors(listOf(s, s2), w.color); val text1 = names && rad >= 62 * dp; val text2 = rad >= 120 * dp
        val outer = Dial(c, w, s, sh, warn, hs, cx, cy, rad); val inner = Dial(c, w2, s2, sh2, false, hs, cx, cy, rad * if (names) .64f else .84f)
        for ((d, col, big) in listOf(Triple(outer, colors[0], text1), Triple(inner, colors[1], text2))) with(d) {
            val th = maxOf(outer.rad * if (d === outer) .09f else .05f, 3 * dp); val ls = (outer.rad * if (d === outer) .1f else .075f).coerceIn(8 * dp, 18 * dp); val line = (outer.rad * .014f).coerceIn(1 * dp, 2.5f * dp); val edge = this.rad - th - outer.rad * .02f
            arc(this.rad, th, 0f, sweep, Colors.GRID); if (d === outer) zones(edge, 3 * dp)
            if (big) marks?.all?.forEach { m -> val a = ang(m); ray(a, edge - outer.rad * (if (m.label != null) .05f else .025f), edge, if (m.label != null) line else line * .7f, if (m.label != null) Colors.INK else Colors.STALE)
                m.label?.let { val k = edge - outer.rad * .07f - ls * .7f; fit(c, it, x(a, k), y(a, k) + ls * .35f, outer.rad * .3f, ls, Colors.INK, Paint.Align.CENTER) } }
            this.sh.value?.let { v -> val zero = if (lo < 0 && hi > 0 && (this.s.unit == "%" || this.s.key == "calc.boost")) ang(0.0) else 0f; val a = ang(v)
                arc(this.rad, th, minOf(a, zero), maxOf(Math.abs(a - zero), .8f), if (this.sh.stale) Colors.STALE else if (this.warn) Colors.WARN else col); ray(a, this.rad - th * 1.3f, this.rad + line, line * 2.2f, ink) }
        }
        if (!names) { // Read at a glance from a car tile: large numbers instead of a scale.
            outer.number(rad * .62f, rad * 1.1f, cy + rad * .06f)
            fit(c, if (sh.value == null) sh.note!! else outer.u, cx, cy + rad * .2f, rad * .9f, rad * .14f, Colors.INK2, Paint.Align.CENTER)
            fit(c, inner.value, cx, cy + rad * .5f, rad * .9f, rad * .34f, if (sh2.stale) Colors.INK2 else colors[1], Paint.Align.CENTER, bold)
            fit(c, if (sh2.value == null) sh2.note!! else if (inner.u == outer.u || inner.u.length < 3) "${s2.short} ${inner.u}" else inner.u, cx, cy + rad * .64f, rad * .9f, rad * .14f, Colors.INK2, Paint.Align.CENTER)
            if (warn) border(c, r); return
        }
        outer.number(rad * .5f, rad * .76f, cy + rad * .12f)
        fit(c, if (sh.value == null) sh.note!! else outer.u, cx, cy + rad * .24f, rad * .6f, maxOf(rad * .1f, 8 * dp), Colors.INK2, Paint.Align.CENTER)
        text.typeface = bold; text.textAlign = Paint.Align.CENTER; text.textSize = maxOf(rad * .2f, 10 * dp); text.color = if (sh2.stale) Colors.INK2 else colors[1]; c.drawText(inner.value, cx, cy + rad * .47f, text); text.typeface = plain
        fit(c, if (sh2.value == null) sh2.note!! else if (inner.u == outer.u || inner.u.length < 3) "${s2.short} ${inner.u}" else inner.u, cx, cy + rad * .59f, rad * .7f, maxOf(rad * .09f, 8 * dp), Colors.INK2, Paint.Align.CENTER)
        if (warn) border(c, r)
    }

    /** What both gauge styles share: where the dial is and how a value turns into an angle. */
    private inner class Dial(val c: Canvas, val w: Widget, val s: Sensor, val sh: Shown, val warn: Boolean, val hs: Float, val cx: Float, val cy: Float, val rad: Float, val start: Float = 150f, val sweep: Float = 240f) {
        val lo = w.low(s); val hi = w.high(s); val u = w.shown(s)
        val marks = Marks.of(Units.convert(lo, s.unit, u), Units.convert(hi, s.unit, u), if (rad >= 100 * dp) 8 else 6)
        val value = sh.value?.let { num(w, s, it) } ?: "—"
        val large = rad >= 72 * dp && marks != null
        val ink = if (sh.stale) Colors.INK2 else if (warn) Colors.WARN else Colors.INK
        fun ang(v: Double) = ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat() * sweep
        fun ang(m: Marks.Mark) = ang(Units.back(m.at, s.unit, u))
        fun x(a: Float, d: Float) = cx + d * cos(Math.toRadians((start + a).toDouble())).toFloat()
        fun y(a: Float, d: Float) = cy + d * sin(Math.toRadians((start + a).toDouble())).toFloat()
        fun ray(a: Float, from: Float, to: Float, width: Float, color: Int) { p.style = Paint.Style.STROKE; p.strokeWidth = width; p.color = color; c.drawLine(x(a, from), y(a, from), x(a, to), y(a, to), p) }
        /** An arc whose outer edge is [outer] from the middle. */
        fun arc(outer: Float, width: Float, from: Float, span: Float, color: Int) { val m = outer - width / 2; p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.BUTT; p.strokeWidth = width; p.color = color; c.drawArc(cx - m, cy - m, cx + m, cy + m, start + from, span, false, p) }
        fun zones(outer: Float, width: Float) { w.warnHigh?.let { if (it < hi) arc(outer, width, ang(it), sweep - ang(it), Colors.WARN) }; w.warnLow?.let { if (it > lo) arc(outer, width, 0f, ang(it), Colors.WARN) } }
        /** The value, sized for the widest number the dial can show so it does not jump around. Without a [line] to stand on it is centered on the dial. Returns its line. */
        fun number(size: Float, max: Float, line: Float?): Float {
            text.typeface = bold; text.textAlign = Paint.Align.CENTER; text.textSize = size
            text.textSize *= minOf(1f, max / listOf(num(w, s, lo), num(w, s, hi), value).maxOf { text.measureText(it) })
            val base = line ?: (cy + text.textSize * .711f / 2); text.color = ink; c.drawText(value, cx, base, text); text.typeface = plain; return base
        }
        fun ends(inset: Float, down: Float, size: Float, align: Boolean) { for ((v, a) in listOf(lo to 0f, hi to sweep))
            fit(c, num(w, s, v), x(a, inset), y(a, inset) + down, rad * .55f, size, Colors.INK2, if (!align) Paint.Align.CENTER else if (a == 0f) Paint.Align.LEFT else Paint.Align.RIGHT) }
    }

    /** A band that fills up around one big number. */
    private fun modern(d: Dial) = with(d) {
        val big = large; val th = (rad * if (big) .11f else .15f).coerceAtLeast(5 * dp); val line = (rad * .018f).coerceIn(1 * dp, 2.5f * dp); val out = rad - line; val ls = (rad * .13f).coerceIn(9 * dp, 20 * dp)
        arc(out, th, 0f, sweep, Colors.GRID); zones(out - th - line, 3 * dp)
        if (big) marks!!.all.forEach { m -> if (m.label == null) ray(ang(m), out - th * 1.25f - rad * .03f, out - th * 1.25f, line * .7f, Colors.STALE); m.label?.let { val a = ang(m); val at = out - th * 1.25f; ray(a, at - rad * .06f, at, line, Colors.INK); val k = at - rad * .09f - ls * .75f
            fit(c, it, x(a, k), y(a, k) + ls * .35f, rad * .4f, ls, Colors.INK, Paint.Align.CENTER) } }
        else ends(out - th * 1.35f, hs * 1.05f, (rad * if (names) .25f else .2f).coerceIn(9 * dp, 20 * dp), true)
        if (sh.value != null) {
            // Trims and other signed values fill from zero, not from the left end.
            val zero = if (lo < 0 && hi > 0 && (s.unit == "%" || s.key == "calc.boost")) ang(0.0) else 0f; val a = ang(sh.value)
            arc(out, th, minOf(a, zero), maxOf(Math.abs(a - zero), .8f), if (sh.stale) Colors.STALE else if (warn) Colors.WARN else w.color ?: Colors.forSensors(listOf(s), null)[0])
            ray(a, out - th * 1.3f, rad + line, line * 2.4f, ink)
        }
        val base = if (big) number(rad * .52f, rad * 1.04f, null) else number(rad * .66f, (out - th * 1.35f) * 1.72f, cy + rad * .17f)
        if (!names) fit(c, name(w, s), cx, cy - rad * .42f, rad * 1.1f, rad * .21f, if (warn) Colors.WARN else Colors.INK2, Paint.Align.CENTER)
        if (sh.value == null) fit(c, sh.note!!, cx, base + rad * .24f, rad * 1.2f, hs, Colors.INK2, Paint.Align.CENTER)
        else if (sh.stale) fit(c, "$u · ${sh.note}", cx, base + rad * .24f, rad * 1.2f, maxOf(rad * .16f, 9 * dp), Colors.WARN, Paint.Align.CENTER) else fit(c, u, cx, base + rad * .24f, rad * .8f, rad * if (big) .16f else .2f, Colors.INK2, Paint.Align.CENTER)
    }

    /** A fuel pump, [h] high and .85 of that wide. */
    private fun pump(c: Canvas, x: Float, y: Float, h: Float) {
        fun box(l: Float, t: Float, r: Float, b: Float, color: Int) { p.style = Paint.Style.FILL; p.color = color; c.drawRoundRect(x + l * h, y + t * h, x + r * h, y + b * h, .05f * h, .05f * h, p) }
        box(.05f, 0f, .53f, .95f, Colors.INK2); box(.13f, .1f, .45f, .4f, Colors.TILE); box(0f, .9f, .58f, 1f, Colors.INK2)
        path.reset(); path.moveTo(x + .53f * h, y + .5f * h); path.rQuadTo(.1f * h, 0f, .1f * h, .1f * h); path.rLineTo(0f, .16f * h); path.rQuadTo(0f, .08f * h, .08f * h, .08f * h); path.rQuadTo(.08f * h, 0f, .08f * h, -.08f * h); path.rLineTo(0f, -.44f * h); path.rLineTo(-.16f * h, -.2f * h)
        p.style = Paint.Style.STROKE; p.strokeWidth = .07f * h; p.color = Colors.INK2; c.drawPath(path, p)
    }

    /** The same in a tile much wider than high, where a dial would be small: a bar across it. */
    private fun bar(d: Dial, r: RectF, top: Float) = with(d) {
        val x0 = r.left + 14 * dp; val len = r.width() - 28 * dp; val h = r.bottom - 6 * dp - top; val th = (h * .2f).coerceIn(6 * dp, 34 * dp); val ls = (h * .13f).coerceIn(9 * dp, 18 * dp); val y0 = r.bottom - 8 * dp - ls * 1.7f - th
        fun at(a: Float) = x0 + len * a / sweep
        fun fill(from: Float, to: Float, y: Float, high: Float, color: Int) { p.style = Paint.Style.FILL; p.color = color; c.drawRect(at(from), y, at(to), y + high, p) }
        fill(0f, sweep, y0, th, Colors.GRID)
        w.warnHigh?.let { if (it < hi) fill(ang(it), sweep, y0 - 5 * dp, 3 * dp, Colors.WARN) }; w.warnLow?.let { if (it > lo) fill(0f, ang(it), y0 - 5 * dp, 3 * dp, Colors.WARN) }
        if (sh.value != null) { val zero = if (lo < 0 && hi > 0 && (s.unit == "%" || s.key == "calc.boost")) ang(0.0) else 0f; val a = ang(sh.value)
            fill(minOf(a, zero), maxOf(a, zero), y0, th, if (sh.stale) Colors.STALE else if (warn) Colors.WARN else w.color ?: Colors.forSensors(listOf(s), null)[0])
            p.color = ink; c.drawRect(at(a) - 2 * dp, y0 - 4 * dp, at(a) + 2 * dp, y0 + th + 2 * dp, p) }
        marks?.all?.forEach { m -> val x = at(ang(m)); p.style = Paint.Style.FILL; p.color = if (m.label != null) Colors.INK2 else Colors.STALE; c.drawRect(x - .6f * dp, y0 + th + 2 * dp, x + .6f * dp, y0 + th + (if (m.label != null) 6 else 4) * dp, p)
            m.label?.let { val a = ang(m); fit(c, it, x, y0 + th + 7 * dp + ls * .85f, len / 8, ls, Colors.INK2, if (a < 1) Paint.Align.LEFT else if (a > sweep - 1) Paint.Align.RIGHT else Paint.Align.CENTER) } }
        // The number and its unit sit together in what is left above the bar.
        val room = y0 - 6 * dp - top; val size = room * .95f; val base = top + room * .5f + size * .3f; val us = size * .4f
        // A percent sign belongs to its number; other units are smaller and follow it. Fuel has a pump for its name.
        val pct = u == "%"; val end = if (pct) "%" else ""; val pump = s.key == "012F" && w.title.isNullOrBlank(); val name = label(w, s).uppercase() + ":"
        text.typeface = plain; text.textSize = us; val uw = if (pct) 0f else text.measureText(u) + 5 * dp; val nw = if (pump) size * .64f + 10 * dp else minOf(text.measureText(name) + 8 * dp, len * .4f)
        text.typeface = bold; text.textSize = size; text.textSize *= minOf(1f, (len - uw - nw) / text.measureText(num(w, s, hi) + end)); text.textAlign = Paint.Align.LEFT; val said = if (sh.value == null) value else value + end; val tw = text.measureText(said); val x = cx - (tw + uw + nw) / 2 + nw; val big = text.textSize
        text.color = ink; c.drawText(said, x, base, text); text.typeface = plain
        // The name is centered on the height of the number. Capitals and digits are both .711 of the text size high.
        text.textSize = us; val ns = us * ((nw - 6 * dp) / text.measureText(name)).coerceIn(.72f, 1f)
        if (pump) pump(c, x - nw, base - big * .711f, big * .711f) else fit(c, name, x - nw, base - (big - ns) * .711f / 2, nw - 6 * dp, ns, Colors.INK2, Paint.Align.LEFT)
        if (sh.value == null || !pct) fit(c, if (sh.value == null) sh.note!! else u, x + tw + 5 * dp, base, len / 2, if (sh.value == null) hs else us, Colors.INK2, Paint.Align.LEFT)
    }

    /** From a short tail behind the middle to a tip on the scale. */
    private fun needle(d: Dial, color: Int) = with(d) { sh.value?.let { v ->
        val a = ang(v); val half = rad * .035f
        path.rewind(); path.moveTo(x(a - 90, half), y(a - 90, half)); path.lineTo(x(a, rad * .93f), y(a, rad * .93f)); path.lineTo(x(a + 90, half), y(a + 90, half)); path.lineTo(x(a + 180, rad * .16f), y(a + 180, rad * .16f)); path.close()
        p.style = Paint.Style.FILL; p.color = if (sh.stale) Colors.STALE else color; c.drawPath(path, p) } }

    /** Two sensors on one round face, like the combined gauges sold for older cars: a long needle for the first, and a small fan at the bottom for the second. */
    private fun combined(c: Canvas, r: RectF, w: Widget, w2: Widget, s: Sensor, s2: Sensor, sh: Shown, sh2: Shown, warn: Boolean, hs: Float) {
        val rad = minOf(r.width() / 2 - 10 * dp, r.height() / 2 - 2 * dp); val cx = r.centerX(); val cy = r.centerY(); val second = Colors.forSensors(listOf(s, s2), w.color)[1]; val line = (rad * .014f).coerceIn(1 * dp, 3 * dp)
        val outer = Dial(c, w, s, sh, warn, hs, cx, cy, rad); val fan = Dial(c, w2, s2, sh2, false, hs, cx, cy + rad * .72f, rad * .4f, 180f, 180f)
        p.style = Paint.Style.STROKE; p.strokeWidth = line; p.color = Colors.INK2; c.drawCircle(cx, cy, rad, p)
        for ((d, ls) in listOf(outer to (rad * .125f).coerceIn(8 * dp, 24 * dp), fan to rad * .075f)) with(d) {
            val main = d === outer; val long = this.rad * if (main) .11f else .16f; val edge = if (main) this.rad - line * 2 else this.rad; val labels = if (main) this.rad >= 55 * dp else ls >= 6.5f * dp; if (main) zones(edge, this.rad * .045f)
            marks?.all?.forEach { m -> val named = m.label != null; ray(ang(m), edge - long * (if (named) 1f else .55f), edge, line * if (named) 1.4f else .7f, if (named) Colors.INK else Colors.INK2)
                if (labels && named) { val k = edge - long - ls * .8f; fit(c, m.label!!, x(ang(m), k), y(ang(m), k) + ls * .35f, this.rad * .4f, ls, Colors.INK, Paint.Align.CENTER) } }
        }
        // The number sits in a window on the face, and the needle sweeps over it like on a real gauge.
        val box = RectF(cx - rad * .33f, cy - rad * .56f, cx + rad * .33f, cy - rad * .16f); p.style = Paint.Style.FILL; p.color = Colors.TILE; c.drawRoundRect(box, rad * .05f, rad * .05f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1 * dp; p.color = Colors.GRID; c.drawRoundRect(box, rad * .05f, rad * .05f, p)
        val roomy = rad >= 80 * dp; outer.number(rad * .34f, rad * .58f, cy - rad * if (roomy) .28f else .24f)
        // On a small dial the window only has room for the number.
        fit(c, sh.note ?: outer.u, cx, cy + rad * if (roomy) -.185f else .27f, rad * .6f, maxOf(rad * .085f, 7 * dp), if (sh.stale && sh.value != null) Colors.WARN else Colors.INK2, Paint.Align.CENTER)
        needle(outer, w.color ?: Colors.NEEDLE); needle(fan, second)
        for ((d, k) in listOf(outer to .07f, fan to .035f)) { p.style = Paint.Style.FILL; p.color = Colors.GRID; c.drawCircle(d.cx, d.cy, rad * k, p); p.color = Colors.INK2; c.drawCircle(d.cx, d.cy, rad * k * .4f, p) }
        // The second value and its unit, together in the middle below the fan.
        val unit = if (fan.u == outer.u || fan.u.length < 3) "${s2.short} ${fan.u}" else fan.u; val said = if (sh2.value == null) "" else " $unit"; val y = cy + rad * .9f; val us = maxOf(rad * .075f, 7 * dp)
        text.typeface = bold; text.textSize = rad * .13f; val nw = text.measureText(fan.value); text.typeface = plain; text.textSize = us; val x = cx - (nw + text.measureText(said)) / 2
        fit(c, fan.value, x, y, rad * .6f, rad * .13f, if (sh2.stale) Colors.INK2 else second, Paint.Align.LEFT, bold); if (said.isNotEmpty()) fit(c, said, x + nw, y, rad * .5f, us, Colors.INK2, Paint.Align.LEFT)
    }

    /** An analog dial: numbers all the way around, a needle from the middle, and the exact value below it. */
    private fun classic(d: Dial) = with(d) {
        val line = (rad * .02f).coerceIn(1 * dp, 3 * dp); val big = rad >= 62 * dp; val ls = (rad * .13f).coerceIn(9 * dp, 20 * dp)
        arc(rad, line, 0f, sweep, Colors.INK2); zones(rad, rad * .06f)
        marks?.all?.forEach { m -> val main = m.label != null
            ray(ang(m), rad - rad * (if (main) .14f else .07f), rad, if (main) line * 1.4f else line * .7f, if (main) Colors.INK else Colors.INK2)
            if (big && main) fit(c, m.label!!, x(ang(m), rad * .82f - ls * .8f), y(ang(m), rad * .82f - ls * .8f) + ls * .35f, rad * .4f, ls, Colors.INK, Paint.Align.CENTER) }
        if (!big || marks == null) ends(rad, hs * 1.1f, hs * .8f, false)
        // The dial counts engine speed in thousands, so it says so.
        fit(c, if (big && marks?.thousands == true) "$u × 1000" else u, cx, cy - rad * .24f, rad * .8f, (rad * .13f).coerceAtLeast(8 * dp), Colors.INK2, Paint.Align.CENTER)
        number(rad * .32f, rad * .85f, cy + rad * .62f)
        if (sh.value == null) fit(c, sh.note!!, cx, cy + rad * .38f, rad * 1.2f, hs, Colors.INK2, Paint.Align.CENTER) else needle(d, w.color ?: Colors.NEEDLE)
        p.style = Paint.Style.FILL; p.color = Colors.GRID; c.drawCircle(cx, cy, rad * .085f, p); p.color = Colors.INK2; c.drawCircle(cx, cy, rad * .035f, p)
    }

    /** One line per reading, with a column for each bank that has it. Every value is in its sensor's usual unit. */
    private fun table(c: Canvas, r: RectF, own: Widget, ss: List<Sensor>, f: Frame) {
        val w = own.copy(unit = null, decimals = null); val lines = Lines.of(ss); val banks = lines.flatMap { it.cells.keys }.distinct().sorted(); val n = maxOf(1, banks.size)
        val pad = 8 * dp; val head = if (banks == listOf(0) && own.title == null) 0f else 1f; val h = (r.height() - pad) / (lines.size + head); val top = r.top + pad / 2
        val fs = (h * .46f).coerceIn(9 * dp, 22 * dp); val names = r.width() * if (n > 2) .22f else .3f; val col = (r.width() - names - pad) / n
        fun right(i: Int) = r.left + names + col * (i + 1)
        if (head > 0) { val y = top + h * .5f + fs * .32f
            own.title?.let { fit(c, it, r.left + pad, y, names - pad, fs * .85f, Colors.INK2, Paint.Align.LEFT) }
            banks.forEachIndexed { i, b -> if (b > 0) { val tw = fit(c, "Bank $b", right(i), y, col - pad * 2, fs * .85f, Colors.INK2, Paint.Align.RIGHT)
                // The same colors as the lines on a chart.
                p.style = Paint.Style.FILL; p.color = when (b) { 1 -> Colors.BANK1; 2 -> Colors.BANK2; else -> Colors.THIRD }; c.drawCircle(right(i) - tw - fs * .5f, y - fs * .28f, fs * .2f, p) } } }
        lines.forEachIndexed { k, l -> val y0 = top + h * (k + head); val y = y0 + h * .5f + fs * .35f
            if (k + head > 0) { p.style = Paint.Style.FILL; p.color = Colors.GRID; c.drawRect(r.left + pad, y0, r.right - pad, y0 + 1 * dp, p) }
            fit(c, l.name, r.left + pad, y, names - pad, fs, Colors.INK2, Paint.Align.LEFT)
            banks.forEachIndexed { i, b -> l.cells[b]?.let { s -> val sh = shown(s, f); val unit = w.shown(s)
                val us = fs * .7f; text.textSize = us; text.typeface = plain; val uw = text.measureText("°F").coerceAtLeast(text.measureText(unit)) // Numbers line up under each other.
                fit(c, if (sh.value == null) "" else unit, right(i) - uw, y, uw + 1, us, Colors.INK2, Paint.Align.LEFT)
                fit(c, sh.value?.let { num(w, s, it) } ?: "—", right(i) - uw - 3 * dp, y, col - uw - pad, fs * 1.1f, if (sh.stale) Colors.INK2 else Colors.INK, Paint.Align.RIGHT) } }
        }
    }

    private fun chart(c: Canvas, r: RectF, own: Widget, all: List<Sensor>, f: Frame) {
        // Sensors in the first one's unit use the scale on the left, which the widget's settings belong to. One other unit gets its usual range on the right.
        val units = all.map { it.unit }.distinct().take(2); val ss = all.filter { it.unit in units }.take(3); val s0 = ss[0]; val u = own.shown(s0); val w = own.copy(unit = u)
        val s2 = ss.firstOrNull { it.unit != s0.unit }; val w2 = s2?.let { Widget(own.id, own.kind, listOf(it.key), own.portrait, own.landscape).run { copy(unit = shown(it)) } }
        fun of(s: Sensor) = if (w2 == null || s.unit == s0.unit) w else w2
        val pad = 8 * dp; val fs = (r.height() * .09f).coerceIn(11 * dp, 16 * dp); val colors = Colors.forSensors(ss, w.color)
        val lo = w.low(s0); val hi = w.high(s0)
        var x = r.left + pad; val ty = r.top + pad + fs * .8f; val span = f.spanMs ?: (w.seconds * 1000L)
        var warned = false
        w.title?.takeIf { it.isNotBlank() }?.let { x += fit(c, it, x, ty, r.width() * .3f, fs, Colors.INK2, Paint.Align.LEFT) + 10 * dp }
        val each = (r.right - pad - x) / ss.size
        ss.forEachIndexed { i, s ->
            val sh = f.summary?.let { Shown(null, false, it(s)) } ?: shown(s, f); val warn = sh.value != null && !sh.stale && of(s).warns(sh.value); warned = warned || warn
            p.style = Paint.Style.FILL; p.color = colors[i]; c.drawCircle(x + 4 * dp, ty - fs * .35f, 4 * dp, p)
            val v = if (sh.value == null) sh.note!! else num(of(s), s, sh.value) + " " + of(s).shown(s)
            val lw = fit(c, s.short, x + 12 * dp, ty, each * .5f, fs, Colors.INK2, Paint.Align.LEFT)
            val vw = fit(c, (if (warn) "⚠ " else "") + v, x + 17 * dp + lw, ty, each - 22 * dp - lw, fs, if (warn) Colors.WARN else if (sh.stale) Colors.INK2 else Colors.INK, Paint.Align.LEFT)
            if (sh.stale && sh.value != null) fit(c, sh.note!!, x + 22 * dp + lw + vw, ty, each - 24 * dp - lw - vw, fs * .85f, Colors.WARN, Paint.Align.LEFT)
            x += each
        }
        text.textSize = fs * .85f
        // Same margin on every chart, so the same moment sits at the same place on all of them.
        val lw = maxOf(text.measureText("-00.0"), text.measureText(num(w, s0, lo)), text.measureText(num(w, s0, hi))) + 5 * dp
        val rw = if (w2 == null) 0f else maxOf(text.measureText(num(w2, s2, w2.low(s2))), text.measureText(num(w2, s2, w2.high(s2)))) + 5 * dp
        val b = RectF(r.left + pad + lw, r.top + pad + fs * 1.5f, r.right - pad - rw, r.bottom - pad - fs * 1.1f)
        if (b.height() < 12 * dp || b.width() < 20 * dp) return
        fun y(v: Double, from: Double = lo, to: Double = hi) = (b.bottom - ((v - from) / (to - from)).coerceIn(0.0, 1.0) * b.height()).toFloat()
        val to = f.now; val from = to - span; fun tx(t: Long) = b.left + (t - from).toFloat() / span * b.width()
        p.strokeCap = Paint.Cap.ROUND; p.style = Paint.Style.STROKE; p.strokeWidth = dp; p.color = Colors.GRID
        val steps = if (b.height() > 70 * dp) 4 else 2
        for (i in 0..steps) {
            val v = lo + (hi - lo) * i / steps; c.drawLine(b.left, y(v), b.right, y(v), p)
            val skip = steps == 4 && b.height() < 110 * dp && i % 2 == 1
            if (!skip) label(c, if (hi - lo <= 2 && w.decimals == null && u == s0.unit) Units.format(v, 2) else num(w, s0, v), b.left - 4 * dp, y(v) + fs * .3f, fs * .85f, Paint.Align.RIGHT, if (w2 == null) Colors.INK2 else colors[0])
            // With two scales, each has the color of its line.
            if (!skip && w2 != null) { val a = w2.low(s2); label(c, num(w2, s2, a + (w2.high(s2) - a) * i / steps), r.right - pad, y(v) + fs * .3f, fs * .85f, Paint.Align.RIGHT, colors[ss.indexOf(s2)]) }
        }
        for (v in listOfNotNull(w.warnLow, w.warnHigh)) if (v > lo && v < hi) { p.color = Colors.WARN; c.drawLine(b.left, y(v), b.right, y(v), p) }
        val sec = span / 1000
        if (f.cursor == null) { label(c, "-${sec}s", b.left, r.bottom - pad * .7f, fs * .85f, Paint.Align.LEFT); label(c, "now", b.right, r.bottom - pad * .7f, fs * .85f, Paint.Align.RIGHT) }
        else { label(c, clock(from), b.left, r.bottom - pad * .7f, fs * .85f, Paint.Align.LEFT); label(c, clock(to), b.right, r.bottom - pad * .7f, fs * .85f, Paint.Align.RIGHT) }
        c.save(); c.clipRect(b.left, b.top - 2 * dp, b.right, b.bottom + 2 * dp)
        ss.forEachIndexed { i, s ->
            val a = of(s).low(s); val z = of(s).high(s)
            fun at(v: Double) = y(v, a, z)
            val pts = f.source.line(s, from, to); path.rewind(); var prev: Pair<Long, Double>? = null; var alone = false
            val gap = staleAfter(s); p.color = colors[i]
            fun dot(q: Pair<Long, Double>) { p.style = Paint.Style.FILL; c.drawCircle(tx(q.first), at(q.second), 1.5f * dp, p) }
            for (q in pts) {
                if (q.second.isNaN()) { if (alone) prev?.let(::dot); prev = null; alone = false; continue }
                val o = prev
                if (o == null || q.first - o.first > gap) { if (alone && o != null) dot(o); path.moveTo(tx(q.first), at(q.second)); alone = true } else { path.lineTo(tx(q.first), at(q.second)); alone = false }
                prev = q
            }
            if (alone) prev?.let(::dot)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * dp; p.strokeJoin = Paint.Join.ROUND; c.drawPath(path, p)
        }
        f.cursor?.let { p.strokeWidth = dp; p.color = Colors.INK; c.drawLine(tx(it), b.top, tx(it), b.bottom, p) }
        c.restore()
        if (warned) border(c, r)
    }

    private fun clock(ms: Long): String { val s = maxOf(0, ms) / 1000; return "%d:%02d".format(s / 60, s % 60) }

    private fun label(c: Canvas, s: String, x: Float, y: Float, size: Float, a: Paint.Align, color: Int = Colors.INK2) { text.typeface = plain; text.textSize = size; text.color = color; text.textAlign = a; c.drawText(s, x, y, text) }

    /** Draws text shrunk (then cut) to fit, and returns the width used. */
    private fun fit(c: Canvas, s: String, x: Float, y: Float, max: Float, size: Float, color: Int, a: Paint.Align, face: Typeface = plain): Float {
        if (max <= 0) return 0f
        text.typeface = face; text.textSize = size; var m = text.measureText(s); var t = s
        if (m > max) { text.textSize = maxOf(size * max / m, size * .72f); m = text.measureText(t)
            while (m > max && t.length > 1) { t = t.dropLast(2) + "…"; if (t.length <= 1) break; m = text.measureText(t); if (t.length < 3) break } }
        text.color = color; text.textAlign = a; c.drawText(t, x, y, text); text.typeface = plain; return m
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
