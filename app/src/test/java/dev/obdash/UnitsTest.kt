package dev.obdash

import dev.obdash.data.*
import dev.obdash.obd.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class UnitsTest {
    private val cat = Sensors.catalog(); private val speed = cat.getValue("010D")
    private fun tile(k: String, unit: String? = null) = Widget(1, Kind.GAUGE, listOf(k), Cell(0, 0, 1, 1), Cell(0, 0, 1, 1), unit = unit)
    @After fun reset() { Units.chosen = emptyMap() }

    @Test fun usByDefaultWithCatalystsInCelsius() {
        assertEquals("62 mph", Units.text(speed, 100.0)); assertEquals("14.4 psi", Units.text(cat.getValue("010B"), 99.0)); for (k in listOf("0105", "010F", "0146", "015C")) assertEquals("203 °F", Units.text(cat.getValue(k), 95.0)); for (k in listOf("013C", "013D", "013E", "013F")) assertEquals("650 °C", Units.text(cat.getValue(k), 650.0)); assertEquals("0.53 gal/h", Units.text(cat.getValue("015E"), 2.0)); assertEquals("100 mi", Units.text(cat.getValue("0131"), 161.0))
        for ((k, u) in listOf("calc.mpg" to "mpg", "gps.alt" to "ft", "calc.torque" to "lb·ft", "0163" to "lb·ft", "010B" to "psi", "010C" to "rpm")) assertEquals(u, Units.shown(cat.getValue(k)))
    }
    @Test fun everyChoiceConverts() {
        for (c in Units.choices) { val s = cat.values.first { Units.choice(it) === c && it.unit == c.base }
            for (u in c.units) { assertTrue("${c.name} $u", u in Units.options(c.base)); Units.chosen = mapOf(c.key to u); assertEquals(u, Units.shown(s)); if (u != c.base) assertNotEquals("${c.name} $u", 7.0, Units.convert(7.0, c.base, u), 1e-6) } }
        Units.chosen = mapOf("speed" to "furlongs"); assertEquals("mph", Units.shown(speed)); Units.chosen = mapOf("temp" to "°C"); assertEquals("°C", Units.shown(cat.getValue("0105")))
    }
    @Test fun tilesFollowTheSettingUnlessTheyHaveTheirOwn() {
        assertEquals("mph", tile("010D").shown(speed)); assertEquals("km/h", tile("010D", "km/h").shown(speed)); assertEquals(120.0, Units.convert(tile("010D").high(speed), "km/h", "mph"), 1e-6); assertEquals(0.0, tile("010D").low(speed), 0.0)
        Units.chosen = mapOf("speed" to "km/h"); assertEquals("km/h", tile("010D").shown(speed)); assertEquals(200.0, tile("010D").high(speed), 0.0); assertEquals("100 km/h", Units.text(speed, 100.0))
    }
    @Test fun graphsConvertTheReadings() {
        assertEquals("mph", Units.view(speed).unit); assertEquals(62.1371, Units.values(speed, listOf(5L to 100.0)).single().second, 1e-6)
        val mpg = cat.getValue("calc.mpg"); Units.chosen = mapOf("economy" to "L/100km"); assertEquals(listOf(2L), Units.values(mpg, listOf(1L to 0.0, 2L to 20.0)).map { it.first }); assertTrue(Units.view(mpg).let { it.max > it.min && it.max.isFinite() }); assertEquals("— L/100km", Units.text(mpg, 0.0))
    }

    @Test fun dialMarksAreRoundNumbers() {
        fun of(lo: Double, hi: Double) = dev.obdash.render.Marks.of(lo, hi, 8)!!.all.mapNotNull { it.label }
        assertEquals(listOf("0", "20", "40", "60", "80", "100", "120"), of(0.0, 120.0)); assertEquals(listOf("0", "1", "2", "3", "4", "5", "6"), of(0.0, 6000.0))
        assertEquals(listOf("0", "50", "100", "150", "200", "250"), of(-40.0, 270.0)); assertEquals(listOf("-10", "0", "10", "20"), dev.obdash.render.Marks.of(-15.0, 22.0, 6)!!.all.mapNotNull { it.label })
        assertNull(dev.obdash.render.Marks.of(0.0, Double.NaN, 8)); assertNull(dev.obdash.render.Marks.of(5.0, 5.0, 8))
    }
}
