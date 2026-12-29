package dev.obdash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.obdash.data.*
import dev.obdash.obd.*
import dev.obdash.render.*
import dev.obdash.ui.SavedSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** The fuel level shown as an average, and engine speed with throttle on one chart. */
@RunWith(AndroidJUnit4::class) @GraphicsMode(GraphicsMode.Mode.NATIVE)
class FuelAndThrottleTest {
    private val cat = Sensors.catalog(); private val fuel = cat.getValue("012F")
    /** Fuel sloshing between 40 and 60 %, read every 5 s. */
    private val slosh = (0..40).map { it * 5000L to if (it % 2 == 0) 40.0 else 60.0 }

    @Test fun fuelIsAveragedOverAMinute() {
        val live = LiveStore(); val src = LiveSource(live)
        assertNull(src.show(fuel, 0)); slosh.forEach { (t, v) -> live.add(Sample("012F", v, "%", t)) }
        assertEquals(200_000L to 50.0, src.show(fuel, 200_000)); assertEquals("the reading itself is kept", 40.0, src.at("012F", 200_000)!!.second, 0.0)
        live.add(Sample("012F", 0.0, "%", 205_000)); assertEquals("one wild reading barely moves it", 45.0, src.show(fuel, 205_000)!!.second, 1.0)
        for (i in 42..60) live.add(Sample("012F", 90.0, "%", i * 5000L)); assertEquals("a minute after filling up", 90.0, src.show(fuel, 300_000)!!.second, 1e-9)
        live.gap(301_000); assertEquals("a dropped connection", 90.0, src.show(fuel, 302_000)!!.second, 1e-9)
    }
    @Test fun otherSensorsAreNot() { val live = LiveStore(); for (i in 0..9) live.add(Sample("010C", i * 100.0, "rpm", i * 100L)); assertEquals(900.0, LiveSource(live).show(cat.getValue("010C"), 900)!!.second, 0.0)
        assertEquals(listOf("012F"), cat.values.filter { it.averageMs > 0 }.map { it.key }) }
    @Test fun recordingsAreAveragedOnlyOnTheDials() {
        val src = SavedSource(mapOf("012F" to slosh), listOf(102_000))
        assertEquals(50.0, src.show(fuel, 100_000)!!.second, 1.0); assertNull("nothing across a disconnect", src.show(fuel, 103_000)); assertEquals(60.0, src.at("012F", 95_000)!!.second, 0.0)
        val line = src.line(fuel, 60_000, 200_000); assertTrue("the line breaks at the disconnect", line.any { it.second.isNaN() })
        assertTrue(line.filter { it.first in 60_000..200_000 && !it.second.isNaN() }.all { it.second in 49.0..51.0 })
    }

    private fun chart(vararg v: Pair<String, Double>, size: Int = 400): Bitmap { ApplicationProvider.getApplicationContext<App>()
        val live = LiveStore(); for ((k, x) in v) for (t in 0L..60_000L step 500) live.add(Sample(k, x, cat.getValue(k).unit, t))
        val w = Presets.page(Presets.Page.ENGINE, null, cat).last(); assertEquals(listOf("010C", "0111"), w.sensors)
        return Bitmap.createBitmap(size * 2, size, Bitmap.Config.ARGB_8888).also { Renderer(1f).draw(Canvas(it), RectF(0f, 0f, size * 2f, size.toFloat()), w, Frame(LiveSource(live), 60_000, cat, true)) } }
    /** How high the line of this color runs in the middle of the chart, 0 at the top. */
    private fun Bitmap.line(c: Int): Double? = (40 until height - 20).filter { getPixel(width / 2, it) == c }.ifEmpty { null }?.average()?.div(height)
    @Test fun throttleHasItsOwnScale() {
        val b = chart("010C" to 1500.0, "0111" to 75.0); val (rpm, throttle) = Colors.forSensors(listOf(cat.getValue("010C"), cat.getValue("0111")), null)
        assertEquals("a quarter of the way up", .73, b.line(rpm)!!, .06); assertEquals("three quarters up", .30, b.line(throttle)!!, .06)
        java.io.File("build/engine-chart.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        for (s in listOf(1, 20, 60, 150, 900)) chart("010C" to 1500.0, "0111" to 75.0, size = s)
    }
    @Test fun noThrottleOnAVehicleWithoutIt() = assertEquals(listOf("010C"), Presets.page(Presets.Page.ENGINE, setOf(0x0C, 0x04), cat).last().sensors)

    @Test fun savedEnginePagesGetThrottle() {
        val new = Presets.page(Presets.Page.ENGINE, null, cat); val old = new.map { if (it.kind == Kind.CHART) it.copy(sensors = listOf("010C")) else it }
        assertEquals(new, Presets.addThrottle("Engine", old)); assertNull("already there", Presets.addThrottle("Engine", new)); assertNull("another page", Presets.addThrottle("Mine", old))
        assertNull("a chart someone changed", Presets.addThrottle("Engine", old.map { if (it.kind == Kind.CHART) it.copy(max = 4000.0) else it }))
        assertNull("no throttle on this vehicle", Presets.addThrottle("Engine", old.filter { it.sensors != listOf("0111") }))
    }

    /** Otherwise the average would start over with one bare reading each time its page is opened. */
    @Test fun fuelIsReadWhileAnotherPageIsOpen() {
        val core = ApplicationProvider.getApplicationContext<App>().core; val c = Cell(0, 0, 4, 4)
        kotlinx.coroutines.runBlocking { core.dao.save(Dashboard.of("Tank", 9, listOf(Widget(1, Kind.GAUGE, listOf("012F"), c, c), Widget(2, Kind.DIGITAL, listOf("0146"), c, c)), vehicle = core.settings.now.vehicle)) }
        core.setDemo(true); core.attach("phone"); core.engine.show("phone", setOf("010C"))
        val until = System.currentTimeMillis() + 20_000
        while (core.engine.live.series("012F") == null && System.currentTimeMillis() < until) { org.robolectric.shadows.ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(20) }
        assertNotNull(core.engine.live.series("012F")); assertNull("only averaged sensors are", core.engine.live.series("0146")); core.detach("phone"); core.setDemo(false)
    }
}
