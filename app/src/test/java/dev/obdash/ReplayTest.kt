package dev.obdash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.obdash.data.*
import dev.obdash.obd.Sensors
import dev.obdash.render.*
import dev.obdash.ui.RecordingTab
import dev.obdash.ui.SavedSource
import dev.obdash.ui.Stretch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** Recordings shown on the dials. */
@RunWith(AndroidJUnit4::class) @GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReplayTest {
    private val series = mapOf("0105" to listOf(0L to 80.0, 16_000L to 90.0, 200_000L to 95.0), "010D" to listOf(0L to 50.0, 300L to 52.0))

    @Test fun aReadingStandsUntilTheNextOne() {
        val s = SavedSource(series, emptyList(), 60_000)
        assertEquals(80.0, s.at("0105", 15_900)!!.second, 0.0); assertEquals(90.0, s.at("0105", 16_000)!!.second, 0.0)
        assertEquals(90.0, s.at("0105", 76_000)!!.second, 0.0); assertNull(s.at("0105", 76_001)); assertNull(s.at("010C", 100))
        assertNull("charts still leave a gap", SavedSource(series, emptyList()).at("0105", 15_900))
    }
    @Test fun nothingIsHeldAcrossADisconnect() { val s = SavedSource(series, listOf(5000L), 60_000); assertNotNull(s.at("0105", 4999)); assertNull(s.at("0105", 5000)); assertNull(s.at("0105", 15_999)); assertNotNull(s.at("0105", 16_000)) }

    private fun draw(key: String, at: Long): IntArray { ApplicationProvider.getApplicationContext<App>(); val b = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888); val cell = Cell(0, 0, 2, 2)
        Renderer(1f).draw(Canvas(b), RectF(0f, 0f, 300f, 300f), Widget(1, Kind.GAUGE, listOf(key), cell, cell), Frame(SavedSource(series, emptyList(), 60_000), at, Sensors.catalog(), true, null, at))
        return IntArray(90_000).also { b.getPixels(it, 0, 300, 0, 0, 300, 300) } }
    @Test fun onlyAnOldReadingLooksOld() {
        assertArrayEquals("coolant is read slowly on purpose", draw("0105", 0), draw("0105", 15_000)); assertFalse(draw("0105", 16_000).contentEquals(draw("0105", 50_000)))
        assertArrayEquals(draw("010D", 300), draw("010D", 2000)); assertFalse("a speed from ten seconds ago is not the speed", draw("010D", 300).contentEquals(draw("010D", 10_300)))
    }
    @Test fun tabsAndPlaces() {
        assertEquals(RecordingTab.DIALS, RecordingTab.of("dials:4")); assertEquals(RecordingTab.GRAPHS, RecordingTab.of("graphs:0")); assertNull(RecordingTab.of("dash"))
        assertEquals(Stretch(10, 20), Stretch(10, 20).around(15, 100)); assertEquals(Stretch(45, 55), Stretch(10, 20).around(50, 100)); assertEquals(Stretch(90, 100), Stretch(10, 20).around(100, 100)); assertEquals(Stretch(0, 100), Stretch(0, 100).around(0, 100))
    }
}
