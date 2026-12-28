package dev.obdash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.TestCarContext
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.obdash.car.DashScreen
import dev.obdash.obd.Link
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CarTest {
    private fun pump(until: () -> Boolean) { val end = System.currentTimeMillis() + 15_000
        while (!until() && System.currentTimeMillis() < end) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20) } }

    @Test fun carShowsTheSavedDashboards() {
        val app = ApplicationProvider.getApplicationContext<App>(); val core = app.core
        val screen = DashScreen(TestCarContext.createCarContext(app)); val ctl = ScreenController(screen)
        fun shot(name: String): Bitmap { val b = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888); screen.paint(Canvas(b), RectF(0f, 80f, 1280f, 720f), 1.33f)
            File("build/car").mkdirs(); FileOutputStream("build/car/$name.png").use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; return b }
        ctl.moveToState(Lifecycle.State.RESUMED); pump { false.also { Thread.sleep(1) } || core.settings.now.lastDashboard >= 0 }
        shot("no-adapter")
        core.setDemo(true); pump { core.engine.link.value is Link.Connected && core.engine.live.series("0105")?.lastValue() != null && core.engine.live.series("010D")?.lastValue() != null }
        assertTrue("" + core.engine.link.value, core.engine.link.value is Link.Connected)
        Thread.sleep(2500); shot("ram")
        val t = screen.onGetTemplate() as NavigationTemplate; val a = t.actionStrip!!.actions
        assertEquals(listOf(R.drawable.ic_car_prev, R.drawable.ic_car_next, R.drawable.ic_car_record), a.map { it.icon!!.icon!!.resId })
        core.launch { core.addDashboard(dev.obdash.data.Presets.Page.O2) }; Thread.sleep(1500); var n = 0; pump { ++n > 30 }
        fun tap(i: Int) = a[i].onClickDelegate!!.sendClick(object : androidx.car.app.OnDoneCallback {})
        tap(1); pump { core.engine.live.series("010E")?.lastValue() != null }; assertNotNull("Next goes to the Engine page", core.engine.live.series("010E")?.lastValue())
        // Back past the first page comes around to the last one, which was just added.
        tap(0); tap(0); pump { core.engine.live.series("0114.v")?.lastValue() != null }
        assertNotNull("the page turn changes what is asked for", core.engine.live.series("0114.v")?.lastValue()); Thread.sleep(2500); shot("o2")
        // Beside a map or music the car gives a tall, narrow space: the upright layout, which shows the same sensors.
        val tall = Bitmap.createBitmap(480, 1000, Bitmap.Config.ARGB_8888); screen.paint(Canvas(tall), RectF(0f, 0f, 480f, 1000f), 1.33f)
        FileOutputStream("build/car/tall.png").use { tall.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val upright = DashScreen::class.java.getDeclaredField("wide").apply { isAccessible = true }; assertFalse(upright.getBoolean(screen)); shot("wide-again"); assertTrue(upright.getBoolean(screen))
        core.toggleRecording(); pump { core.recorder.current.value != null }; assertEquals(R.drawable.ic_car_stop, (screen.onGetTemplate() as NavigationTemplate).actionStrip!!.actions[2].icon!!.icon!!.resId)
        core.toggleRecording(); pump { core.recorder.current.value == null }; ctl.moveToState(Lifecycle.State.DESTROYED)
    }

    @Test fun tilesShowTheSavedDashboards() {
        val app = ApplicationProvider.getApplicationContext<App>(); val core = app.core
        val car = TestCarContext.createCarContext(app)
        fun level(n: Int) { car.updateHandshakeInfo(androidx.car.app.HandshakeInfo("test", n)) }
        level(8); val screen = dev.obdash.car.TileScreen(car); val ctl = ScreenController(screen)
        core.setDemo(true); ctl.moveToState(Lifecycle.State.RESUMED)
        fun items() = when (val t = screen.onGetTemplate()) {
            is androidx.car.app.model.SectionedItemTemplate -> (t.sections[0] as androidx.car.app.model.GridSection).itemsDelegate.let { d -> (0 until d.size).map { i -> var g: androidx.car.app.model.GridItem? = null
                d.requestItemRange(i, i, object : androidx.car.app.OnDoneCallback { override fun onSuccess(b: androidx.car.app.serialization.Bundleable?) { @Suppress("UNCHECKED_CAST") g = (b!!.get() as List<androidx.car.app.model.GridItem>)[0] } }); g!! } }
            is androidx.car.app.model.GridTemplate -> t.singleList?.items.orEmpty().map { it as androidx.car.app.model.GridItem }
            else -> emptyList() }
        fun head() = (screen.onGetTemplate() as androidx.car.app.model.SectionedItemTemplate).header!!
        pump { core.engine.live.series("010D")?.lastValue() != null && core.engine.live.series("0105")?.lastValue() != null && items().isNotEmpty() }
        assertTrue(items().isNotEmpty()); assertTrue(items().all { it.image != null && it.title == null })
        Thread.sleep(1500); File("build/car").mkdirs()
        items().forEachIndexed { i, t -> val b = (t.image!!.icon!!.loadDrawable(app) as android.graphics.drawable.BitmapDrawable).bitmap
            FileOutputStream("build/car/tile-$i.png").use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        assertEquals("large tiles where the car has them", androidx.car.app.model.GridSection.ITEM_SIZE_EXTRA_LARGE, ((screen.onGetTemplate() as androidx.car.app.model.SectionedItemTemplate).sections[0] as androidx.car.app.model.GridSection).itemSize)
        level(1); assertTrue("an older car", items().all { !it.title.toString().isBlank() }); level(8)
        val first = head().title.toString()
        fun next() = head().endHeaderActions[1].onClickDelegate!!.sendClick(object : androidx.car.app.OnDoneCallback {})
        next(); pump { head().title.toString() != first }; assertNotEquals(first, head().title.toString())
        ctl.moveToState(Lifecycle.State.DESTROYED); core.setDemo(false)
    }

    @Test fun everySensorGetsOneTile() {
        val c = dev.obdash.data.Presets.HIDDEN; fun w(k: dev.obdash.data.Kind, vararg s: String) = dev.obdash.data.Widget(1, k, s.toList(), c, c)
        val t = dev.obdash.car.tiles(listOf(w(dev.obdash.data.Kind.TABLE, "0106", "0108"), w(dev.obdash.data.Kind.GAUGE, "010D", "010C"), w(dev.obdash.data.Kind.CHART, "010C", "0106")))
        assertEquals(listOf("010D", "010C", "0106", "0108"), t.map { it.sensors.single() })
    }

    @Test fun aWholePageFitsWithoutScrolling() {
        assertEquals("split screen", 6 to 230, dev.obdash.car.room(770, 700)); assertEquals("a small radio", 4 to 176, dev.obdash.car.room(800, 400))
        assertEquals("full screen", 8 to 212, dev.obdash.car.room(944, 576)); assertEquals("a large screen", 12 to 276, dev.obdash.car.room(1200, 1060))
        val k = dev.obdash.data.Kind.GAUGE; fun g(n: Int, w: Int = 4) = dev.obdash.data.Cell(0, 0, w, 4).let { dev.obdash.data.Widget(n.toLong(), k, listOf("s$n"), it, it) }
        for (room in listOf(3, 6, 10)) for (n in 1..4 * room) { val t = dev.obdash.car.arrange((1..n).map { g(it) }, room)
            assertTrue("$n in $room", t.size <= room && t.all { it.size in 1..4 }); assertEquals((1..n).map { "s$it" }.toSet(), t.flatten().flatMap { it.sensors }.toSet()) }
        assertEquals("the largest keeps its own tile", listOf("s7"), dev.obdash.car.arrange((1..6).map { g(it) } + g(7, 12), 3).first { it.size == 1 && it[0].id == 7L }[0].sensors)
        val c = g(9).copy(kind = dev.obdash.data.Kind.CHART, sensors = listOf("s1", "s2")); assertEquals("a chart only where there is room", listOf(3, 2), listOf(3, 2).map { dev.obdash.car.arrange(listOf(g(1), c), it).size })
    }

    @Test fun theDialsFillTheScreen() {
        fun r(l: Int, t: Int, r: Int, b: Int) = android.graphics.Rect(l, t, r, b)
        assertEquals("nothing reported yet", r(0, 0, 800, 400), dev.obdash.car.room(null, 800, 400))
        // These areas are what Android Auto reported on an 800x480 and a 1280x720 screen.
        assertEquals("full screen, space kept for the buttons", r(12, 12, 788, 388), dev.obdash.car.room(r(12, 88, 788, 388), 800, 400))
        assertEquals("small split screen", r(22, 24, 464, 376), dev.obdash.car.room(r(22, 34, 464, 376), 800, 400))
        assertEquals("full screen, buttons in a column", r(100, 16, 1174, 684), dev.obdash.car.room(r(100, 16, 1174, 684), 1190, 700))
        assertEquals("left of the split", r(12, 16, 758, 684), dev.obdash.car.room(r(12, 96, 758, 684), 1190, 700))
        assertEquals("right of the split", r(792, 24, 1178, 676), dev.obdash.car.room(r(792, 88, 1178, 676), 1190, 700))
        assertEquals("an area that does not fit", r(0, 0, 800, 400), dev.obdash.car.room(r(12, 96, 1174, 684), 800, 400))
    }

    @Test fun releaseBuildsOnlyTrustAndroidAuto() {
        val app = ApplicationProvider.getApplicationContext<App>()
        val hosts = androidx.car.app.validation.HostValidator.Builder(app).addAllowedHosts(R.array.car_hosts).build().allowedHosts
        assertEquals(setOf("com.google.android.projection.gearhead"), hosts.keys)
        val keys = hosts.values.single(); assertEquals(4, keys.toSet().size); assertTrue(keys.all { it.matches(Regex("[0-9a-f]{64}")) })
    }
}
