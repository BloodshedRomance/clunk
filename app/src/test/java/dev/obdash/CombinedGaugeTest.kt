package dev.obdash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.obdash.data.*
import dev.obdash.obd.*
import dev.obdash.render.*
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** The combined speed and engine speed gauge in the Classic style. */
@RunWith(AndroidJUnit4::class) @GraphicsMode(GraphicsMode.Mode.NATIVE)
class CombinedGaugeTest {
    @After fun reset() { GaugeStyle.now = GaugeStyle.MODERN }

    private fun draw(kmh: Double?, rpm: Double?, size: Int = 400): Bitmap {
        ApplicationProvider.getApplicationContext<App>(); GaugeStyle.now = GaugeStyle.CLASSIC
        val cat = Sensors.catalog(); val sup = setOf(0x0C, 0x0D); val live = LiveStore()
        kmh?.let { live.add(Sample("010D", it, "km/h", 1000)) }; rpm?.let { live.add(Sample("010C", it, "rpm", 1000)) }
        val w = Presets.page(Presets.Page.DRIVE, sup, cat).first { it.sensors.size == 2 }
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { Renderer(1f).draw(Canvas(it), RectF(0f, 0f, size.toFloat(), size.toFloat()), w, Frame(LiveSource(live), 1000, cat, true, sup)) }
    }
    private fun Bitmap.needle(xs: IntRange) = xs.any { x -> (0 until height).any { y -> getPixel(x, y) == Colors.NEEDLE } }

    @Test fun needleFollowsSpeed() {
        val slow = draw(20.0, 1000.0); val fast = draw(170.0, 1000.0)
        assertTrue(slow.needle(20..150)); assertFalse(slow.needle(250..380))
        assertTrue(fast.needle(250..380)); assertFalse(fast.needle(20..150))
    }
    @Test fun noNeedleWithoutAReading() { assertFalse(draw(null, 1000.0).needle(0..399)) }
    @Test fun drawsAtAnySize() { for (s in listOf(1, 20, 60, 120, 900)) { draw(56.0, 1700.0, s); draw(null, null, s) } }
}
