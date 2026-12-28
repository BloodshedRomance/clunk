package dev.obdash

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.obdash.data.*
import dev.obdash.obd.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DataTest {
    private lateinit var db: Db; private var now = 1_000_000L; private val wall0 = 1_798_000_000_000L
    private val info = AdapterInfo("ELM327 v1.5", '6', mapOf("7E8" to setOf(0x0C)))
    @Before fun open() { db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), Db::class.java).allowMainThreadQueries().build() }
    @After fun close() = db.close()
    private fun rec() = Recorder(db.dao(), { now }, { wall0 + now })
    private suspend fun Recorder.rpm(v: Double) = on(EngineEvent.Reading(Sample("010C", v, "rpm", now)))

    @Test fun recordsGapsAndExports() = runBlocking {
        val r = rec(); val id = r.start()
        repeat(5) { now += 200; r.rpm(700.0 + it) }
        now += 100; r.on(EngineEvent.Down("Bluetooth connection lost", now)); now += 30_000; r.on(EngineEvent.Up(info, now)); now += 200; r.rpm(900.0); r.stop()
        assertEquals(6, db.dao().series(id, "010C").size); assertEquals(listOf("start", "disconnect", "connect", "stop"), db.dao().events(id).map { it.kind })
        val f = File.createTempFile("obdtest", ".csv"); Export.csv(db.dao(), id, f); val l = f.readLines()
        assertEquals("time_utc,elapsed_s,type,pid,name,value,unit,note", l[0]); assertEquals(1 + 6 + 4, l.size)
        assertTrue(l.all { it.split(",").size == 8 }); assertTrue(l[7].contains("disconnect") && l[7].contains("Bluetooth connection lost")); assertTrue(l.none { ",0.0," in it })
        assertTrue(l[2].contains(",0.200,sample,010C,Engine speed,700.0,rpm,"))
        val j = File.createTempFile("obdtest", ".json"); Export.json(db.dao(), id, j); val o = Json.parseToJsonElement(j.readText()).jsonObject
        assertEquals(6, o["samples"]!!.jsonArray.size); assertEquals(4, o["events"]!!.jsonArray.size); assertEquals("CAN 11-bit 500k", o["protocol"]!!.jsonPrimitive.content)
        assertEquals("rpm", o["samples"]!!.jsonArray[0].jsonObject["unit"]!!.jsonPrimitive.content)
    }
    @Test fun automaticTrip() = runBlocking {
        val r = rec(); r.autoLog = true
        r.rpm(0.0); assertNull(r.current.value); repeat(20) { now += 200; r.rpm(700.0) }; assertTrue(r.current.value!!.auto)
        repeat(50) { now += 1000; r.rpm(0.0); r.tick() }; assertNotNull(r.current.value); repeat(15) { now += 1000; r.rpm(0.0) }; assertNull(r.current.value)
        repeat(20) { now += 200; r.rpm(700.0) }; assertNotNull("next start is a new trip", r.current.value)
        r.stop(); repeat(50) { now += 200; r.rpm(700.0) }; assertNull("a manual stop is respected", r.current.value)
    }
    @Test fun autoTripSurvivesShortDropButNotLong() = runBlocking {
        val r = rec(); r.autoLog = true; repeat(20) { now += 200; r.rpm(700.0) }; val id = r.current.value!!.id
        r.on(EngineEvent.Down("x", now)); now += 60_000; r.tick(); r.on(EngineEvent.Up(info, now)); r.rpm(700.0); assertEquals(id, r.current.value!!.id)
        r.on(EngineEvent.Down("x", now)); now += 301_000; r.tick(); assertNull(r.current.value); assertNotNull(db.dao().session(id)!!.endedAt)
    }
    @Test fun recoversAfterBeingKilled() = runBlocking {
        val a = rec(); val id = a.start(); now += 1000; a.rpm(700.0); a.tick(); now += 60_000
        val b = rec(); assertEquals(id, b.recover()); now += 500; b.rpm(800.0); b.tick()
        assertEquals(listOf(1000L, 61_500L), db.dao().series(id, "010C").map { it.t }); assertEquals("resume", db.dao().events(id).last().kind)
        now += 3600_000; val c = rec(); assertNull(c.recover()); assertEquals(wall0 + 1_000_000 + 61_500, db.dao().session(id)!!.endedAt)
    }
    @Test fun recordingStartedWhileConnectedNamesTheAdapter() = runBlocking {
        val r = rec(); r.on(EngineEvent.Up(info, now)); val s = db.dao().session(r.start())!!; assertEquals("ELM327 v1.5" to "CAN 11-bit 500k", s.adapter to s.protocol)
    }
    @Test fun onlyChosenSensorsAreSaved() = runBlocking {
        val r = rec(); r.keys = setOf("0105"); val id = r.start(); now += 10; r.rpm(1.0); r.on(EngineEvent.Reading(Sample("0105", 90.0, "°C", now))); r.stop()
        assertEquals(listOf("0105"), db.dao().sensors(id).map { it.sensor })
    }
    @Test fun demoIsMarkedEverywhere() = runBlocking {
        val r = rec(); r.demo = true; val id = r.start(); now += 10; r.rpm(700.0); r.stop(); val s = db.dao().session(id)!!
        assertTrue(s.demo); assertTrue(Export.fileName(s, "csv").startsWith("DEMO-")); val f = File.createTempFile("obdtest", ".csv"); Export.csv(db.dao(), id, f); assertTrue("DEMO" in f.readText())
    }
    @Test fun layoutsSurviveSaving() = runBlocking {
        val p = Presets.ram(); db.dao().addAll(p.mapIndexed { i, (n, w) -> Dashboard.of(n, i, w) })
        assertEquals(p.map { it.second }, db.dao().dashboardsNow().map { it.parsed() })
        val d = db.dao().dashboardsNow()[0]; val w = d.parsed().map { if (it.sensors == listOf("0105")) it.copy(unit = "°F", locked = true, warnHigh = 110.0) else it }
        db.dao().save(Dashboard.of("Renamed", d.position, w, d.id)); val back = db.dao().dashboardsNow(); assertEquals(3, back.size); assertEquals(w, back[0].parsed()); assertEquals("Renamed", back[0].name)
    }
    @Test fun presetsFitTheGrid() = Presets.ram().forEach { (n, ws) ->
        assertEquals(ws.size, ws.map { it.id }.toSet().size)
        for (land in listOf(false, true)) { val shown = ws.filter { it.cell(land) != Presets.HIDDEN }
            for (a in shown) { assertEquals("$n $a", a.cell(land), Grid.clamp(a.cell(land), land)); shown.forEach { b -> assertTrue("$n ${a.sensors} ${b.sensors} $land", a.id == b.id || !a.cell(land).overlaps(b.cell(land))) } }
            ws.flatMap { it.sensors }.forEach { assertTrue(it, it in Sensors.catalog()) } }
    }
    @Test fun lockedAndOverlappingMovesAreRefused() {
        val w = Presets.ram()[1].second; assertNull(Grid.place(w, w[0].id, Cell(0, 3, 12, 6), false))
        val one = listOf(w[0]); assertEquals(Cell(0, 18, 12, 6), Grid.place(one, w[0].id, Cell(-5, 99, 40, 6), false)!![0].portrait); assertEquals(w[0].landscape, Grid.place(one, w[0].id, Cell(0, 3, 6, 6), false)!![0].landscape)
        assertNull(Grid.place(listOf(w[0].copy(locked = true)), w[0].id, Cell(0, 3, 6, 6), false))
    }
}
