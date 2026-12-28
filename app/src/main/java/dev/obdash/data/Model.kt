package dev.obdash.data

import dev.obdash.obd.Sensor
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

enum class Kind(val label: String) { DIGITAL("Number"), GAUGE("Gauge"), CHART("Chart") }

/** Position on the dashboard grid. */
@Serializable data class Cell(val x: Int, val y: Int, val w: Int, val h: Int) {
    fun overlaps(o: Cell) = x < o.x + o.w && o.x < x + w && y < o.y + o.h && o.y < y + h
}

@Serializable
data class Widget(
    val id: Long,
    val kind: Kind,
    val sensors: List<String>,
    val portrait: Cell,
    val landscape: Cell,
    val title: String? = null,
    /** Display unit. Ranges and warnings below are kept in the sensor's own unit so changing this never changes their meaning. */
    val unit: String? = null,
    val color: Int? = null,
    val min: Double? = null,
    val max: Double? = null,
    val warnLow: Double? = null,
    val warnHigh: Double? = null,
    val decimals: Int? = null,
    val seconds: Int = 60,
    val locked: Boolean = false,
) {
    fun cell(land: Boolean) = if (land) landscape else portrait
    fun at(land: Boolean, c: Cell) = if (land) copy(landscape = c) else copy(portrait = c)
    fun shown(s: Sensor) = unit ?: dev.obdash.obd.Units.shown(s)
    fun low(s: Sensor) = min ?: dev.obdash.obd.Units.end(s.min, s.unit, shown(s))
    fun high(s: Sensor) = max ?: dev.obdash.obd.Units.end(s.max, s.unit, shown(s))
    fun warns(v: Double) = (warnLow != null && v < warnLow) || (warnHigh != null && v > warnHigh)
}

object Grid {
    fun cols(land: Boolean) = if (land) 24 else 12
    fun rows(land: Boolean) = if (land) 12 else 24
    const val MIN_W = 2; const val MIN_H = 2

    fun clamp(c: Cell, land: Boolean): Cell {
        val w = c.w.coerceIn(MIN_W, cols(land)); val h = c.h.coerceIn(MIN_H, rows(land))
        return Cell(c.x.coerceIn(0, cols(land) - w), c.y.coerceIn(0, rows(land) - h), w, h)
    }

    /** Moves or resizes one widget. Returns null (no change) for a locked widget or if it would cover another. */
    fun place(all: List<Widget>, id: Long, to: Cell, land: Boolean): List<Widget>? {
        val w = all.firstOrNull { it.id == id } ?: return null
        val c = clamp(to, land)
        if (w.locked || all.any { it.id != id && it.cell(land).overlaps(c) }) return null
        return all.map { if (it.id == id) it.at(land, c) else it }
    }

    fun freeSpot(all: List<Widget>, land: Boolean, w: Int, h: Int): Cell? {
        for ((ww, hh) in listOf(w to h, w / 2 to h, w / 2 to h / 2, 2 to 2)) {
            if (ww < MIN_W || hh < MIN_H) continue
            for (y in 0..rows(land) - hh) for (x in 0..cols(land) - ww) { val c = Cell(x, y, ww, hh); if (all.none { it.cell(land).overlaps(c) }) return c }
        }
        return null
    }
}

object Presets {
    enum class Page(val label: String) { BLANK("Blank"), BASIC("Basic"), TRIMS("Fuel trims"), O2("O2 sensors"), RAM("Ram 4.7L") }
    fun suggest(vehicle: String): Page? = if ("Ram" in vehicle && "4.7L" in vehicle) Page.RAM else null

    /** A ready-made page. [supported] is what the vehicle reports, or null if that is not known yet; then nothing is left out. */
    fun page(p: Page, supported: Set<Int>?, cat: Map<String, Sensor>): List<Widget> = when (p) {
        Page.BLANK -> emptyList()
        Page.BASIC -> basic().let { if (supported == null) it else fit(it, supported, cat, true) }
        Page.TRIMS -> ram()[2].second.let { if (supported == null) it else fit(it, supported, cat) }
        Page.RAM -> ram()[0].second.let { if (supported == null) it else fit(it, supported, cat) }
        Page.O2 -> { val have = if (supported == null) emptyList() else cat.values.filter { it.isNarrowbandO2 && it.pid in supported }
            if (supported == null) ram()[1].second else stack(have.mapIndexed { i, s -> Widget(i + 1L, Kind.CHART, listOf(s.key), HIDDEN, HIDDEN, min = 0.0, max = 1.0) }) }
    }

    private val COMMON = listOf("010C", "0105", "010D", "0104", "0111", "0106", "0107", "calc.trim1", "010F", "010B", "0110", "010E", "0142", "012F", "0133", "011F", "0108", "0109")

    /** Leaves out what the vehicle does not report, or with [swap] puts another common reading in its place. */
    fun fit(ws: List<Widget>, supported: Set<Int>, cat: Map<String, Sensor>, swap: Boolean = false): List<Widget> {
        fun has(k: String) = cat[k]?.availableOn(supported, cat) == true
        val used = ws.flatMap { it.sensors }.filter(::has).toMutableSet()
        val out = ws.mapNotNull { w -> val s = w.sensors.filter(::has)
            if (s.isNotEmpty()) w.copy(sensors = s) else if (!swap) null
            else COMMON.firstOrNull { it !in used && has(it) }?.let { used += it; Widget(w.id, w.kind, listOf(it), w.portrait, w.landscape) } }
        return if (out.size < ws.size && out.all { it.kind == Kind.CHART }) stack(out) else out
    }

    /** Fills the page evenly: one column upright, two sideways. */
    private fun stack(ws: List<Widget>): List<Widget> { val l = ws.take(12); if (l.isEmpty()) return l
        val h = Grid.rows(false) / l.size; val cols = if (l.size > 1) 2 else 1; val rows = (l.size + cols - 1) / cols; val lh = Grid.rows(true) / rows; val lw = Grid.cols(true) / cols
        return l.mapIndexed { i, w -> w.copy(portrait = Cell(0, i * h, Grid.cols(false), h), landscape = Cell(i / rows * lw, i % rows * lh, lw, lh)) } }

    /** The starting page: readings nearly every vehicle has, and no warning limits, since those depend on the vehicle. */
    @Synchronized fun basic(): List<Widget> { n = 0
        return listOf(
            w(Kind.GAUGE, listOf("010C"), Cell(0, 0, 7, 6), Cell(0, 0, 6, 7)), w(Kind.GAUGE, listOf("0105"), Cell(7, 0, 5, 6), Cell(6, 0, 6, 7)),
            d("010D", Cell(0, 6, 4, 3), Cell(0, 7, 4, 5)), d("0104", Cell(4, 6, 4, 3), Cell(4, 7, 4, 5)), d("0111", Cell(8, 6, 4, 3), Cell(8, 7, 4, 5)),
            d("0106", Cell(0, 9, 4, 3), Cell(12, 0, 4, 3)), d("0107", Cell(4, 9, 4, 3), Cell(16, 0, 4, 3)), d("calc.trim1", Cell(8, 9, 4, 3), Cell(20, 0, 4, 3)),
            w(Kind.CHART, listOf("010C"), Cell(0, 12, 12, 6), Cell(12, 3, 12, 4)), w(Kind.CHART, listOf("0106", "0107"), Cell(0, 18, 12, 6), Cell(12, 7, 12, 5)) { it.copy(min = -25.0, max = 25.0) },
        ) }

    private var n = 0L
    private fun w(k: Kind, s: List<String>, p: Cell, l: Cell, f: (Widget) -> Widget = { it }) = f(Widget(++n, k, s, p, l))
    private fun d(s: String, p: Cell, l: Cell, f: (Widget) -> Widget = { it }) = w(Kind.DIGITAL, listOf(s), p, l, f)

    /** Pages for a two-bank V8 with four O2 sensors. */
    @Synchronized
    fun ram(): List<Pair<String, List<Widget>>> {
        n = 0
        val overview = listOf(
            w(Kind.GAUGE, listOf("010C"), Cell(0, 0, 7, 6), Cell(0, 0, 6, 7)) { it.copy(warnHigh = 5000.0) },
            w(Kind.GAUGE, listOf("0105"), Cell(7, 0, 5, 6), Cell(6, 0, 6, 7)) { it.copy(min = 40.0, max = 130.0, warnHigh = 112.0) },
            d("0104", Cell(0, 6, 4, 3), Cell(0, 7, 4, 5)),
            d("013C", Cell(4, 6, 4, 3), Cell(4, 7, 4, 5)) { it.copy(warnHigh = 900.0) },
            d("013D", Cell(8, 6, 4, 3), Cell(8, 7, 4, 5)) { it.copy(warnHigh = 900.0) },
            d("0106", Cell(0, 9, 4, 3), Cell(12, 0, 4, 3)), d("0108", Cell(0, 12, 4, 3), Cell(12, 3, 4, 3)),
            d("0107", Cell(4, 9, 4, 3), Cell(16, 0, 4, 3)), d("0109", Cell(4, 12, 4, 3), Cell(16, 3, 4, 3)),
            d("calc.trim1", Cell(8, 9, 4, 3), Cell(20, 0, 4, 3)) { it.copy(warnLow = -15.0, warnHigh = 15.0) },
            d("calc.trim2", Cell(8, 12, 4, 3), Cell(20, 3, 4, 3)) { it.copy(warnLow = -15.0, warnHigh = 15.0) },
            w(Kind.CHART, listOf("calc.trim1", "calc.trim2"), Cell(0, 15, 12, 5), Cell(12, 6, 12, 6)) { it.copy(min = -25.0, max = 25.0) },
            w(Kind.CHART, listOf("010C"), Cell(0, 20, 12, 4), Cell(0, 0, 2, 2)),
        )
        // RPM already has a gauge in landscape; there is no room to repeat it as a chart there.
        val o = overview.dropLast(1) + overview.last().copy(landscape = HIDDEN)
        fun o2(k: String, y: Int, lx: Int, ly: Int) = w(Kind.CHART, listOf("$k.v"), Cell(0, y, 12, 6), Cell(lx, ly, 12, 6)) { it.copy(min = 0.0, max = 1.0) }
        return listOf(
            "Ram 4.7L" to o,
            "O2 sensors" to listOf(o2("0114", 0, 0, 0), o2("0115", 6, 0, 6), o2("0118", 12, 12, 0), o2("0119", 18, 12, 6)),
            "Trims and catalysts" to listOf(
                w(Kind.CHART, listOf("0106", "0107"), Cell(0, 0, 12, 6), Cell(0, 0, 12, 6)) { it.copy(min = -25.0, max = 25.0, title = "Bank 1 trims") },
                w(Kind.CHART, listOf("0108", "0109"), Cell(0, 6, 12, 6), Cell(12, 0, 12, 6)) { it.copy(min = -25.0, max = 25.0, title = "Bank 2 trims") },
                w(Kind.CHART, listOf("013C", "013D"), Cell(0, 12, 12, 6), Cell(0, 6, 12, 6)) { it.copy(min = 200.0, max = 1000.0, title = "Catalysts") },
                w(Kind.CHART, listOf("010C"), Cell(0, 18, 12, 6), Cell(12, 6, 12, 6)),
            ),
        )
    }

    /** Off-grid: this widget is not shown in that orientation. */
    val HIDDEN = Cell(-10, -10, 2, 2)
    val defaultLogged = setOf("010C", "0105", "0104", "010D", "0106", "0107", "0108", "0109", "calc.trim1", "calc.trim2",
        "013C", "013D", "013E", "013F", "0114.v", "0115.v", "0118.v", "0119.v")
}
