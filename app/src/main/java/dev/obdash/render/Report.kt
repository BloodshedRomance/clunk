package dev.obdash.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import dev.obdash.data.Analysis
import dev.obdash.data.EventRow
import dev.obdash.data.Session
import dev.obdash.data.Widget
import dev.obdash.obd.Pace
import dev.obdash.obd.Sensor
import dev.obdash.obd.Sensors
import dev.obdash.obd.Units
import java.io.OutputStream
import java.text.DateFormat
import java.util.Date

/** Everything a report needs, held in memory. Series are (ms since start, value). */
class ReportData(val session: Session, val series: Map<String, List<Pair<Long, Double>>>, val events: List<EventRow>, val source: Source, val length: Long)

/** One piece of a report, [height] units tall at a page width of [Report.WIDTH]. Drawn the same on screen and in the PDF. */
class Block(val height: Float, val title: String, val draw: (Canvas, RectF) -> Unit)

object Report {
    const val WIDTH = 560f
    private const val LINE = 17f
    private fun paint(size: Float, c: Int, a: Paint.Align = Paint.Align.LEFT) = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = c; textAlign = a; fontFeatureSettings = "tnum" }
    private fun clock(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

    fun blocks(d: ReportData, charts: List<Widget>, xy: Pair<String, String>?): List<Block> = buildList {
        add(summary(d))
        for ((k, n) in listOf("calc.trim1" to "bank 1", "calc.trim2" to "bank 2")) trimMap(d, k, n)?.let(::add)
        for (w in charts) add(chart(d, w))
        xy?.let { (x, y) -> scatter(d, x, y)?.let(::add) }
    }

    private fun summary(d: ReportData): Block {
        val cat = Sensors.catalog(); val rows = d.series.keys.filter { !it.startsWith("gps.l") }.mapNotNull { k -> cat[k]?.let { s -> Analysis.stat(Units.values(s, d.series[k]!!))?.let { Units.view(s) to it } } }.sortedBy { it.first.key }
        val down = outages(d); val head = listOfNotNull(if (d.session.demo) "DEMO DATA, not from a vehicle" else null,
            "Recorded ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(d.session.startedAt))}, ${clock(d.length)} long", d.session.protocol.takeIf { it.isNotBlank() },
            if (down.first > 0) "Disconnected ${down.first} times, ${down.second / 1000} s in all. Those gaps are left empty." else null)
        return Block(20 + LINE * (rows.size + head.size + 1.6f), "Summary") { c, r ->
            var y = r.top + 18; head.forEachIndexed { i, t -> c.drawText(t, r.left + 8, y, paint(11f, if (i == 0 && d.session.demo) Colors.WARN else Colors.INK2)); y += LINE }
            // A phone held upright has room for three columns; the PDF and landscape show all five.
            val cols = (if (r.width() > 480) listOf("Lowest" to 230f, "Average" to 165f, "Highest" to 100f, "Per s" to 55f, "Readings" to 8f) else listOf("Lowest" to 108f, "Average" to 58f, "Highest" to 8f)).map { (t, x) -> t to r.width() - x }; y += 6
            val room = cols[0].second - 45; val np = paint(11f, Colors.INK)
            c.drawText("Sensor", r.left + 8, y, paint(10f, Colors.INK2)); cols.forEach { (t, x) -> c.drawText(t, r.left + x, y, paint(10f, Colors.INK2, Paint.Align.RIGHT)) }; y += LINE
            for ((s, a) in rows) { var n = "${s.name} (${s.unit})"; if (np.measureText(n) > room) n = "${s.short} (${s.unit})"; c.drawText(n, r.left + 8, y, np)
                listOf(Units.format(a.min, s.decimals), Units.format(a.mean, maxOf(1, s.decimals)), Units.format(a.max, s.decimals), "%.1f".format(a.perSecond), "${a.n}").zip(cols) { t, (_, x) -> c.drawText(t, r.left + x, y, paint(11f, Colors.INK, Paint.Align.RIGHT)) }; y += LINE }
        }
    }

    private fun wrap(c: Canvas, t: String, x: Float, y0: Float, w: Float) { val p = paint(9.5f, Colors.INK2); var line = ""; var y = y0
        for (s in t.split(" ")) { if (p.measureText("$line $s") > w) { c.drawText(line, x, y, p); y += 12; line = s } else line = "$line $s".trim() }; c.drawText(line, x, y, p) }

    private fun outages(d: ReportData): Pair<Int, Long> { var n = 0; var ms = 0L; var at: Long? = null
        for (e in d.events) if (e.kind == "disconnect") { n++; if (at == null) at = e.t } else if (e.kind == "connect" || e.kind == "stop") at?.let { ms += e.t - it; at = null }
        return n to ms }

    private fun chart(d: ReportData, own: Widget) = Block(146f, "") { c, r ->
        val w = Sensors.catalog()[own.sensors.first()]?.let { own.copy(unit = own.shown(it)) } ?: own
        val note: (Sensor) -> String = { s ->
            val u = w.shown(s); val f = { v: Double -> Units.format(Units.convert(v, s.unit, u), Units.digits(s, u)) }
            Analysis.stat(d.series[s.key].orEmpty())?.let { "${f(it.min)} to ${f(it.max)} $u" } ?: "no data"
        }
        Renderer(1f).draw(c, r, w, Frame(d.source, d.length, Sensors.catalog(), true, null, -1, d.length, note))
    }

    private fun trimMap(d: ReportData, key: String, bank: String): Block? {
        val m = Analysis.map(d.series["010C"] ?: return null, d.series["0104"] ?: return null, d.series[key] ?: return null, 500.0, 10.0) ?: return null
        val rows = m.rows.size; val cols = m.rows[0].size; val ch = 24f
        return Block(74 + rows * ch, "Combined fuel trim by engine speed and load, $bank") { c, r ->
            val left = r.left + 58; val top = r.top + 8; val cw = minOf(60f, (r.width() - 74) / cols); val step = if (cw > 34) 1 else 2; val num = minOf(11f, cw * .3f)
            m.rows.forEachIndexed { i, row -> val y = top + (rows - 1 - i) * ch
                c.drawText("${Units.format(m.y0 + i * m.yStep, 0)}–${Units.format(m.y0 + (i + 1) * m.yStep, 0)}%", left - 6, y + ch * .65f, paint(9f, Colors.INK2, Paint.Align.RIGHT))
                row.forEachIndexed { j, b -> val q = RectF(left + j * cw + 1, y + 1, left + (j + 1) * cw - 1, y + ch - 1)
                    // The number carries the meaning; the tint only helps the eye find the far-off squares.
                    val p = paint(num, Colors.INK, Paint.Align.CENTER); val f = Paint().apply { color = if (b == null) Colors.PAGE else if (b.mean > 0) 0xFF00A888.toInt() else 0xFF9887EF.toInt(); if (b != null) alpha = (Math.abs(b.mean) / 20).coerceIn(0.0, 1.0).let { (it * 190).toInt() } }
                    c.drawRoundRect(q, 3f, 3f, f); if (b != null) c.drawText((if (b.mean > 0) "+" else "") + Units.format(b.mean, 1), q.centerX(), y + ch * .65f, p) } }
            for (j in 0..cols) if (j % step == 0) c.drawText(Units.format(m.x0 + j * m.xStep, 0), left + j * cw, top + rows * ch + 13, paint(9f, Colors.INK2, Paint.Align.CENTER))
            wrap(c, "Engine speed (rpm) across, load up. Average %. Plus means fuel was being added (lean), minus means taken away (rich). Blank squares had fewer than 5 readings.", r.left + 8, top + rows * ch + 30, r.width() - 16)
        }
    }

    private fun scatter(d: ReportData, xk: String, yk: String): Block? {
        val cat = Sensors.catalog(); val sx = Units.view(cat[xk] ?: return null); val sy = Units.view(cat[yk] ?: return null)
        val pts = Analysis.pair(Units.values(cat.getValue(xk), d.series[xk].orEmpty()), Units.values(cat.getValue(yk), d.series[yk].orEmpty()), if (sx.pace == Pace.SLOW) 7000 else 1500); if (pts.size < 2) return null
        fun range(v: List<Double>): Pair<Double, Double> { val a = v.min(); val b = v.max(); val p = ((b - a) * .05).coerceAtLeast(.01); return a - p to b + p }
        val (x0, x1) = range(pts.map { it.second }); val (y0, y1) = range(pts.map { it.third })
        return Block(270f, "${sy.name} against ${sx.name.replaceFirstChar { it.lowercase() }}") { c, r ->
            val b = RectF(r.left + 50, r.top + 10, r.right - 14, r.bottom - 36); val g = Paint().apply { color = Colors.GRID }
            for (i in 0..4) { val y = b.bottom - b.height() * i / 4; c.drawLine(b.left, y, b.right, y, g); c.drawText(Units.format(y0 + (y1 - y0) * i / 4, maxOf(1, sy.decimals)), b.left - 5, y + 3, paint(9f, Colors.INK2, Paint.Align.RIGHT))
                c.drawText(Units.format(x0 + (x1 - x0) * i / 4, sx.decimals), b.left + b.width() * i / 4, b.bottom + 12, paint(9f, Colors.INK2, Paint.Align.CENTER)) }
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.forSensors(listOf(sy), null)[0]; alpha = 110 }
            // Enough dots to show the shape without making the file huge.
            val step = maxOf(1, pts.size / 6000); for (i in pts.indices step step) { val (_, x, y) = pts[i]; c.drawCircle((b.left + (x - x0) / (x1 - x0) * b.width()).toFloat(), (b.bottom - (y - y0) / (y1 - y0) * b.height()).toFloat(), 1.8f, p) }
            c.drawText("${sx.short} (${sx.unit}) across, ${sy.short} (${sy.unit}) up", r.left + 8, r.bottom - 8, paint(9.5f, Colors.INK2))
        }
    }

    /** A4 pages in the light colors, whatever the app is using. */
    fun pdf(name: String, blocks: List<Block>, out: OutputStream) = Colors.using(Colors.Look.LIGHT) {
        val doc = PdfDocument(); var n = 0; var page: PdfDocument.Page? = null; var y = 0f; val m = 17f
        try {
            for (b in blocks) { val h = b.height + (if (b.title.isEmpty()) 8 else 30)
                if (page == null || y + h > 842 - 26) { page?.let(doc::finishPage); page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, ++n).create()); y = 24f
                    page.canvas.drawText(if (n == 1) name else "$name, page $n", m, y, paint(if (n == 1) 15f else 9f, Colors.INK)); y += 14 }
                val c = page!!.canvas; if (b.title.isNotEmpty()) { c.drawText(b.title, m, y + 14, paint(12.5f, Colors.INK)); y += 22 }
                b.draw(c, RectF(m, y, m + WIDTH, y + b.height)); y += b.height + 8 }
            page?.let(doc::finishPage); doc.writeTo(out)
        } finally { doc.close() }
    }
}
