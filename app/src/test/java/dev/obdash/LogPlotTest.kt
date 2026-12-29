package dev.obdash

import androidx.test.core.app.ApplicationProvider
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.obdash.data.Session
import dev.obdash.data.use
import dev.obdash.obd.Sensors
import dev.obdash.render.*
import dev.obdash.ui.Stretch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogPlotTest {
    private val cat = Sensors.catalog()
    private fun track(k: String, n: Int, every: Long = 500, drops: LongArray = longArrayOf(), v: (Int) -> Double) = Track(cat.getValue(k), LongArray(n) { it * every }, DoubleArray(n, v), drops)
    private fun Track.lines(from: Long, to: Long, cols: Int) = mutableListOf<Pair<Long?, Double>>().also { l -> trace(from, to, cols) { t, v -> l += t to v } }

    @Test fun valuesAtTheCursor() {
        val t = track("010C", 100, drops = longArrayOf(10_200)) { it.toDouble() }
        assertNull(t.at(-1)); assertEquals(0.0, t.at(0)!!, 0.0); assertEquals(2.0, t.at(1_400)!!, 0.0); assertEquals(20.0, t.at(10_100)!!, 0.0); assertNull("nothing right after a drop", t.at(10_300)); assertEquals(21.0, t.at(10_500)!!, 0.0)
        assertEquals(99.0, t.at(52_000)!!, 0.0); assertNull("nothing long after the last reading", t.at(60_000)); assertEquals(2.0 to 4.0, t.range(1_000, 2_000)); assertNull(t.range(1_001, 1_400))
    }
    @Test fun slowReadingsStayOneLine() { val t = track("0111", 50, 4_000) { 1.0 }; assertTrue(t.lines(0, t.last, 500).none { it.first == null }); assertEquals(1.0, t.at(7_900)!!, 0.0) }
    @Test fun longTripsKeepTheirSpikesAndGaps() {
        val t = track("010C", 100_000, 100, longArrayOf(5_000_050)) { if (it == 77_777) 6000.0 else 700.0 + it % 7 }; val l = t.lines(0, t.last, 800)
        assertTrue("${l.size}", l.size < 800 * 5); assertTrue(l.any { it.second == 6000.0 }); assertEquals(1, l.count { it.first == null }); assertEquals(l.mapNotNull { it.first }.sorted(), l.mapNotNull { it.first })
        assertEquals("close up, every reading", 12, t.lines(1_000, 2_000, 800).size)
    }
    @Test fun zoomKeepsTheMomentAndTheEnds() {
        val s = Stretch(0, 100_000); val z = s.change(25_000, 2f, 0, 100_000); assertEquals(Stretch(12_500, 62_500), z); assertEquals(s, z.change(25_000, 0.1f, 0, 100_000)); assertEquals(Stretch(50_000, 100_000), z.change(25_000, 1f, 90_000, 100_000))
        assertEquals(2000L, (1..20).fold(s) { a, _ -> a.change(100_000, 10f, 0, 100_000) }.span); assertEquals(1000L, Stretch(0, 1000).change(500, 4f, 0, 1000).span)
    }
    @Test fun scalesAreRoundAndSharedByTwins() {
        assertEquals(0.0 to 6000.0, LogData.nice(600.0, 5638.0)); for ((a, b) in listOf(5.0 to 5.0, 0.0 to 0.0, -20.0 to 25.0, 0.01 to 0.88, 65535.0 to 65535.0)) LogData.nice(a, b).let { assertTrue("$a $b $it", it.first <= a && it.second >= b && it.second > it.first) }
        val d = LogData(Session(startedAt = 0), listOf(track("0106", 9) { -10.0 + it }, track("0108", 9) { it * 2.0 }, track("010C", 9) { 700.0 }), 4000); assertEquals(d.scale("0106"), d.scale("0108")); assertNotEquals(d.scale("0106"), d.scale("010C"))
        val c = LogData(Session(startedAt = 0), listOf(track("0105", 9) { 93.0 + it % 3 }, track("010D", 9) { 0.0 }), 4000); c.scale("0105").let { assertTrue("$it", it.second - it.first >= 25 && it.first <= 93) }; assertEquals("nothing below zero", 0.0, c.scale("010D").first, 0.0)
    }
    @Test fun gaugeStylesDrawAndAreRemembered() {
        val core = androidx.test.core.app.ApplicationProvider.getApplicationContext<App>().core; assertEquals("MODERN", core.settings.now.gauges)
        core.settings.gauges("CLASSIC"); assertEquals("CLASSIC", core.settings.now.gauges); core.settings.gauges("MODERN"); assertEquals(GaugeStyle.MODERN, GaugeStyle.named("gone"))
        val cat = dev.obdash.obd.Sensors.catalog(); val live = dev.obdash.obd.LiveStore(); live.add(dev.obdash.obd.Sample("010D", 60.0, "km/h", 0))
        fun px(g: GaugeStyle, key: String, size: Int, unit: String? = null): IntArray { GaugeStyle.now = g; val cell = dev.obdash.data.Cell(0, 0, 2, 2); val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            Renderer(2f).draw(Canvas(b), android.graphics.RectF(0f, 0f, size.toFloat(), size.toFloat()), dev.obdash.data.Widget(1, dev.obdash.data.Kind.GAUGE, key.split("+"), cell, cell, unit = unit, warnHigh = 50.0), Frame(LiveSource(live), 0, cat, true)); return IntArray(size * size).also { b.getPixels(it, 0, size, 0, 0, size, size) } }
        // Big, small and tiny; with a value, without one, and in a unit with no round marks.
        for (n in listOf(600, 200, 40)) { assertFalse(px(GaugeStyle.MODERN, "010D", n).contentEquals(px(GaugeStyle.CLASSIC, "010D", n))); for (g in GaugeStyle.entries) { px(g, "010C", n); px(g, "010D+010C", n); px(g, "0106+0104", n); px(g, "calc.mpg", n, "L/100km") } }
        GaugeStyle.now = GaugeStyle.MODERN
    }
    @Test fun drawsInEveryLook() {
        val d = LogData(Session(startedAt = 0), listOf(track("010C", 4000) { 1500 + 900 * Math.sin(it / 90.0) }, track("010D", 4000) { 40 + 30 * Math.sin(it / 200.0) }, track("0105", 400, 5000) { 90.0 + it % 3 }, track("0106", 4000, drops = longArrayOf(900_000)) { 5 * Math.sin(it / 9.0) }), 2_000_000)
        for (l in Colors.Look.entries) { Colors.look = l; val b = Bitmap.createBitmap(1080, 900, Bitmap.Config.ARGB_8888); LogPlot(2.6f).draw(Canvas(b), 1080f, 900f, d, listOf("010C" to 0, "010D" to 1, "0105" to 2, "0106" to 3), "010C", 0, 2_000_000, 700_000)
            val px = IntArray(1080 * 900).also { b.getPixels(it, 0, 1080, 0, 0, 1080, 900) }.toSet(); for (i in 0..3) assertTrue("$l line $i", LogPlot.color(i) in px); File("build/plot").mkdirs(); File("build/plot/$l.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        Colors.look = Colors.Look.DARK
    }

    @Test fun everyThemeIsReadableOnEveryBackground() {
        fun lum(c: Int) = androidx.core.graphics.ColorUtils.calculateLuminance(c)
        fun contrast(a: Int, b: Int) = (maxOf(lum(a), lum(b)) + .05) / (minOf(lum(a), lum(b)) + .05)
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); c.getSharedPreferences("settings", 0).edit().clear().commit(); val s = dev.obdash.data.Settings(c)
        assertEquals("SIGNATURE", s.now.theme)
        try { for (l in Colors.Look.entries) for (t in Colors.Theme.entries) { s.look(l.name); s.theme(t.name); Colors.use(dev.obdash.data.Settings(c).now); val at = "$l $t"
                assertEquals(l, Colors.look); assertEquals(t, Colors.theme); assertEquals(at, 3, setOf(Colors.BANK1, Colors.BANK2, Colors.WARN).size)
                for (x in listOf(Colors.BANK1, Colors.BANK2, Colors.WARN)) assertTrue("$at ${Integer.toHexString(x)}", contrast(x, Colors.TILE) >= 2.8); for (x in listOf(Colors.INK, Colors.INK2)) assertTrue(at, contrast(x, Colors.TILE) >= 4.5)
                Colors.using(Colors.Look.LIGHT) { assertEquals(0xFFFFFFFF.toInt(), Colors.TILE); assertTrue(at, contrast(Colors.INK, Colors.TILE) > 10) } }
            s.theme("ORIGINAL"); Colors.use(s.now); val all = dev.obdash.obd.Sensors.catalog()
            fun of(vararg k: String) = Colors.forSensors(k.map { all[it]!! }, null)
            assertEquals("as released", listOf(Colors.THIRD), of("010C")); assertEquals(listOf(Colors.BANK1, Colors.BANK2), of("0106", "0108")); s.theme("SIGNATURE"); Colors.use(s.now); assertEquals(listOf(Colors.BANK1, Colors.BANK2), of("010D", "010C"))
            s.ownColors(Colors.swatches[3], Colors.swatches[9]); Colors.use(dev.obdash.data.Settings(c).now); assertEquals("CUSTOM", s.now.theme); assertEquals(Colors.swatches[3], Colors.BANK1); assertEquals(Colors.swatches[9], Colors.BANK2)
        } finally { Colors.look = Colors.Look.DARK; Colors.theme = Colors.Theme.SIGNATURE; c.getSharedPreferences("settings", 0).edit().clear().commit() }
    }
}
