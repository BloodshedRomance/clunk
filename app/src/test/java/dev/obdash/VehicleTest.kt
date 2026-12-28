package dev.obdash

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.obdash.bt.Radio
import dev.obdash.data.*
import dev.obdash.obd.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** The whole app, with only the Bluetooth link replaced. */
@RunWith(AndroidJUnit4::class)
class VehicleTest {
    private fun wait(what: String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 15_000
        while (!ok()) { assertTrue(what, System.currentTimeMillis() < end); shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(20) } }

    @Test fun firstConnectionAndRecognizingVehicles() {
        val core = ApplicationProvider.getApplicationContext<App>().core
        fun pages(v: Long) = runBlocking { core.dao.dashboardsNow(v) }
        wait("starting pages") { pages(1).size == 5 }; assertEquals(listOf("Drive", "Engine", "Fuel", "Temps", "Data"), pages(1).map { it.name }); assertEquals("", core.vehicles.get(1)!!.name)
        val sim = SimAdapter(core.clock).apply { lacks = setOf(0x08, 0x09, 0x0D, 0x11, 0x18, 0x19, 0x3D) }; core.stand = sim
        core.settings.adapter(SavedAdapter("AA", "Sim", Radio.CLASSIC)); core.useAdapter()
        wait("connected") { core.engine.link.value is Link.Connected }; wait("fitted") { !core.settings.fit && pages(1)[0].parsed().none { "010D" in it.sensors } }
        wait("all fitted") { pages(1).last().parsed().none { "0111" in it.sensors } }; val keys = pages(1).flatMap { it.parsed() }.flatMap { it.sensors }; assertTrue("vehicle's own sensors", "0146" in keys); assertTrue("$keys", keys.all { core.catalog().getValue(it).availableOn(core.engine.info.value!!.supported, core.catalog()) })

        core.vehicles.update(1) { it.copy(vin = "1M8GDM9AXKP042788") }; core.settings.byVin(true)
        runBlocking { core.addVehicle("Van") }; assertEquals("the adapter comes along", "AA", core.settings.now.adapter?.address)
        // It connects, finds the first vehicle's VIN, and goes back to it on its own.
        wait("recognized") { core.settings.now.vehicle == 1L && core.engine.link.value is Link.Connected }
        assertFalse("not in a saved scan", runBlocking { core.scan().second }.contains("1M8GDM9AXKP042788"))

        core.settings.byVin(false); runBlocking { core.switchVehicle(2) }; wait("van") { core.engine.link.value is Link.Connected }
        assertEquals(2L, core.settings.now.vehicle); runBlocking { core.deleteVehicle(2) }; assertEquals(1L, core.settings.now.vehicle); assertTrue(pages(2).isEmpty()); assertEquals(5, pages(1).size)
        runBlocking { core.deleteVehicle(1) }; assertNotNull("the last one stays", core.vehicles.get(1)); runBlocking { core.release() }
    }
}
