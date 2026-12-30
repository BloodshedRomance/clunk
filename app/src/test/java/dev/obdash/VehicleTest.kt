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

    @Test fun offersTheSearchOnceAndKeepsItPerVehicle() {
        val core = ApplicationProvider.getApplicationContext<App>().core; val sim = SimAdapter(core.clock, 1).apply { lacks = setOf(0x0D) }; core.stand = sim
        core.settings.adapter(SavedAdapter("AA", "Sim", Radio.CLASSIC)); core.useAdapter(); wait("offered") { core.offer.value != null }
        assertEquals("1M8GDM9AK", core.settings.kind); assertEquals(1L, core.offer.value!!.vehicle); assertEquals("only the kind is kept", "", core.vehicles.get(1)!!.vin)
        core.startSearch(); assertNull("not asked again", core.offer.value); assertTrue(core.settings.offered); wait("found some") { core.finder.state.value.search.hits.isNotEmpty() }
        core.stopSearch(); wait("stopped and saved") { !core.finder.state.value.running && core.settings.search.hits.isNotEmpty() }; val had = core.settings.search
        core.addCustom(had.hits.map { it.sensor(0) }); assertEquals(had.hits.size, core.settings.now.custom.size); wait("the data log takes them") { core.available().count { it.custom != null } == had.hits.size }

        // Another kind of vehicle on the same adapter is noticed, and one added on its own starts from nothing.
        sim.vin = "1D7HA18P17S000000".let { v -> (("0123456789X").map { v.take(8) + it + v.drop(9) }).first { dev.obdash.data.Vin.problem(it) == null } }
        core.startSearch(); wait("noticed") { core.finder.state.value.note?.contains("different kind") == true }; assertEquals(had, core.settings.search)
        runBlocking { core.addVehicle("Ram") }; assertFalse(core.finder.state.value.search.started); assertTrue(core.settings.now.custom.isEmpty()); wait("offered again") { core.offer.value?.vehicle == 2L }; assertEquals("2007 Dodge", core.offer.value!!.about)
        runBlocking { core.switchVehicle(1) }; assertEquals(had, core.finder.state.value.search); assertEquals(had.hits.size, core.settings.now.custom.size); runBlocking { core.release() }
    }
    @Test fun firstConnectionAndRecognizingVehicles() {
        val core = ApplicationProvider.getApplicationContext<App>().core
        fun pages(v: Long) = runBlocking { core.dao.dashboardsNow(v) }
        wait("starting pages") { pages(1).size == 5 }; assertEquals(listOf("Drive", "Engine", "Fuel", "Temps", "Data"), pages(1).map { it.name }); assertEquals("", core.vehicles.get(1)!!.name)
        val sim = SimAdapter(core.clock).apply { lacks = setOf(0x08, 0x09, 0x0D, 0x11, 0x18, 0x19, 0x3D) }; core.stand = sim
        core.settings.adapter(SavedAdapter("AA", "Sim", Radio.CLASSIC)); core.useAdapter()
        wait("connected") { core.engine.link.value is Link.Connected }; wait("fitted") { !core.settings.fit && pages(1)[0].parsed().none { "010D" in it.sensors } }
        wait("all fitted") { pages(1).last().parsed().none { "0111" in it.sensors } }; val keys = pages(1).flatMap { it.parsed() }.flatMap { it.sensors }; assertTrue("vehicle's own sensors", "0146" in keys); assertTrue("$keys", keys.all { core.catalog().getValue(it).availableOn(core.engine.info.value!!.supported, core.catalog()) })

        core.vehicles.update(1) { it.copy(vin = "1M8GDM9AXKP042788") }; core.settings.readVin(dev.obdash.data.ReadVin.KNOWN)
        runBlocking { core.addVehicle("Van") }; assertEquals("the adapter comes along", "AA", core.settings.now.adapter?.address)
        // It connects, finds the first vehicle's VIN, and goes back to it on its own.
        wait("recognized") { core.settings.now.vehicle == 1L && core.engine.link.value is Link.Connected }
        assertFalse("not in a saved scan", runBlocking { core.scan().second }.contains("1M8GDM9AXKP042788"))

        core.settings.readVin(dev.obdash.data.ReadVin.OFF); runBlocking { core.switchVehicle(2) }; wait("van") { core.engine.link.value is Link.Connected }
        assertEquals(2L, core.settings.now.vehicle); runBlocking { core.deleteVehicle(2) }; assertEquals(1L, core.settings.now.vehicle); assertTrue(pages(2).isEmpty()); assertEquals(5, pages(1).size)
        runBlocking { core.deleteVehicle(1) }; assertNotNull("the last one stays", core.vehicles.get(1)); runBlocking { core.release() }
    }

    @Test fun loadedVehicleIsNamedOnTop() {
        val core = ApplicationProvider.getApplicationContext<App>().core; assertEquals("nothing until one is known", "", core.vehicleTitle())
        core.vehicles.update(1) { it.copy(vin = "1D7HA18P17S000000") }; assertEquals("from the VIN", "2007 Dodge", core.vehicleTitle())
        core.vehicles.update(1) { it.copy(name = "Ram 4.7L") }; assertEquals("Ram 4.7L", core.vehicleTitle())
        runBlocking { core.addVehicle("Van") }; assertEquals("follows a switch", "Van", core.vehicleTitle()); runBlocking { core.switchVehicle(1) }; assertEquals("Ram 4.7L", core.vehicleTitle())
        core.setDemo(true); wait("demo") { core.demo.value }; assertEquals("the demo is nobody's vehicle", "", core.vehicleTitle()); core.setDemo(false); wait("no demo") { !core.demo.value }
        assertEquals("Drive", dev.obdash.car.named("", "Drive")); assertEquals("Van · Drive", dev.obdash.car.named("Van", "Drive")); assertEquals("Ram 4.7L", dev.obdash.car.named("Ram 4.7L", "Ram 4.7L"))
    }

    @Test fun aVinIsConfirmedThenSavedOrBorrowed() {
        val core = ApplicationProvider.getApplicationContext<App>().core
        fun pages(v: Long) = runBlocking { core.dao.dashboardsNow(v) }
        wait("starting pages") { pages(1).size == 5 }
        val mine = "1M8GDM9AXKP042788"; val other = "1D7HA18P17S000000"
        val first = core.vinFound(mine)!!; assertEquals("asking saves nothing", "", core.vehicles.get(1)!!.vin); assertFalse(first.fresh)
        runBlocking { core.saveVin(first) }; assertEquals(mine, core.vehicles.get(1)!!.vin); assertEquals("no second vehicle", 1, core.vehicles.flow.value.size); assertNull("already known", core.vinFound(mine))

        // Temporary: its own pages, and nothing of it is left after going back.
        val f = core.vinFound(other)!!; assertTrue(f.fresh); runBlocking { core.borrowVehicle(f) }; val t = core.settings.now.vehicle
        assertNotEquals(1L, t); assertEquals("2007 Dodge (temporary)", core.vehicleTitle()); assertEquals(5, pages(t).size); assertEquals("mine is untouched", mine, core.vehicles.get(1)!!.vin)
        assertEquals("a saved one is recognized", 1L, core.vinFound(mine)!!.saved!!.id); runBlocking { core.saveVin(core.vinFound(mine)!!) }
        assertEquals(1L, core.settings.now.vehicle); assertNull(core.vehicles.get(t)); assertTrue(pages(t).isEmpty()); assertEquals(5, pages(1).size)

        // Kept after all: it stays when switching.
        runBlocking { core.borrowVehicle(core.vinFound(other)!!) }; val k = core.settings.now.vehicle; core.keepVehicle(k); assertEquals("2007 Dodge", core.vehicleTitle())
        runBlocking { core.switchVehicle(1) }; assertEquals(other, core.vehicles.get(k)!!.vin); assertEquals(5, pages(k).size); runBlocking { core.deleteVehicle(k) }

        // Restarting the app forgets a temporary one and goes back.
        runBlocking { core.borrowVehicle(core.vinFound(other)!!) }; val r = core.settings.now.vehicle; runBlocking { core.deleteVehicle(1) }; assertNotNull("the only saved one stays", core.vehicles.get(1))
        val again = Core(ApplicationProvider.getApplicationContext()); assertEquals(1L, again.settings.now.vehicle); assertNull(again.vehicles.get(r)); assertEquals(mine, again.vehicles.get(1)!!.vin); wait("pages gone") { pages(r).isEmpty() }; assertEquals(5, pages(1).size)
    }

    @Test fun profilesLoadByVinOrByDefault() {
        val core = ApplicationProvider.getApplicationContext<App>().core; val mine = "1M8GDM9AXKP042788"; val other = "1D7HA18P17S000000".let { v -> "0123456789X".map { v.take(8) + it + v.drop(9) }.first { dev.obdash.data.Vin.problem(it) == null } }
        assertEquals("off unless chosen", dev.obdash.data.ReadVin.OFF, core.settings.now.readVin)
        val sim = SimAdapter(core.clock, 1).apply { vin = mine }; core.stand = sim; core.settings.adapter(SavedAdapter("AA", "Sim", Radio.CLASSIC)); core.settings.offered = true; core.settings.kind = ""
        fun plug(v: String) { runBlocking { core.release() }; sim.vin = v; core.useAdapter(); wait("connected") { core.engine.link.value is Link.Connected } }
        plug(mine); Thread.sleep(300); assertNull("off never asks", core.asking.value)

        // New vehicles are asked about, and the blank first one takes the name.
        core.settings.readVin(dev.obdash.data.ReadVin.ANY); plug(mine); wait("asked") { core.asking.value?.vin == mine }
        runBlocking { core.saveVin(core.asking.value!!, "Ford Maverick", start = true) }; assertNull(core.asking.value); assertEquals("Ford Maverick", core.vehicleTitle()); assertEquals(1, core.vehicles.flow.value.size); assertEquals(1L, core.settings.now.start)
        plug(other); wait("asked about the other") { core.asking.value?.vin == other }; runBlocking { core.saveVin(core.asking.value!!, "Ram") }; val ram = core.settings.now.vehicle; assertNotEquals(1L, ram); assertEquals("Ram", core.vehicleTitle()); assertEquals("default stays", 1L, core.settings.now.start)
        plug(mine); wait("known one loads by itself") { core.settings.now.vehicle == 1L }; assertNull(core.asking.value)

        // Known only: an unknown vehicle falls back to the default and is not asked about.
        core.settings.readVin(dev.obdash.data.ReadVin.KNOWN); runBlocking { core.switchVehicle(ram) }; wait("back to mine") { core.settings.now.vehicle == 1L }
        core.settings.readVin(dev.obdash.data.ReadVin.OFF); runBlocking { core.switchVehicle(ram) }; core.settings.readVin(dev.obdash.data.ReadVin.KNOWN)
        plug("11111111111111111"); wait("default") { core.settings.now.vehicle == 1L }; assertNull(core.asking.value); runBlocking { core.release() }

        // The default is what the app starts with, until that vehicle is deleted.
        core.settings.readVin(dev.obdash.data.ReadVin.OFF); runBlocking { core.switchVehicle(ram) }; assertEquals(1L, Core(ApplicationProvider.getApplicationContext()).settings.now.vehicle)
        runBlocking { core.release(); core.deleteVehicle(1) }; assertEquals(0L, core.settings.now.start)
    }
    @Test fun aNamedVehicleCanTakeTheVin() {
        val core = ApplicationProvider.getApplicationContext<App>().core; core.vehicles.update(1) { it.copy(name = "My Ram") }; val f = core.vinFound("1M8GDM9AXKP042788")!!; assertTrue(f.fresh)
        runBlocking { core.saveVin(f, "Bus", mine = true) }; assertEquals("My Ram", core.vehicleTitle()); assertEquals(f.vin, core.vehicles.get(1)!!.vin); assertEquals(1, core.vehicles.flow.value.size)
        assertEquals("Ford Maverick", dev.obdash.data.VinLookup.short(dev.obdash.data.Model("FORD", listOf("Maverick"), "2022")))
    }
}
