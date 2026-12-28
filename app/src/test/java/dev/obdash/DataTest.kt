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
    @Test fun everyPresetFitsAnyVehicle() {
        val small = setOf(0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0F, 0x14, 0x15); val cat = Sensors.catalog()
        for (sup in listOf(null, small, setOf(0x0C), emptySet())) for (p in Presets.Page.entries) { val ws = Presets.page(p, sup, cat); assertEquals("$p", ws.size, ws.map { it.id }.toSet().size)
            for (land in listOf(false, true)) { val shown = ws.filter { it.cell(land) != Presets.HIDDEN }; for (a in shown) { assertEquals("$p $a", a.cell(land), Grid.clamp(a.cell(land), land)); shown.forEach { b -> assertTrue("$p $sup $land", a.id == b.id || !a.cell(land).overlaps(b.cell(land))) } } }
            if (sup != null) assertTrue("$p $sup", ws.flatMap { it.sensors }.all { cat.getValue(it).availableOn(sup, cat) }) }
        assertEquals("missing readings are replaced", Presets.basic().size, Presets.fit(Presets.basic(), small, cat, true).size); assertEquals(listOf("0114.v", "0115.v"), Presets.page(Presets.Page.O2, small, cat).flatMap { it.sensors })
        assertEquals("nothing to change on the Ram", Presets.ram()[0].second, Presets.fit(Presets.ram()[0].second, SimAdapter({ 0 }).let { s -> (1..0x42).filter { s.value(it) != null }.toSet() }, cat))
    }
    /** Whatever a vehicle reports, a page it can fill has no holes, and no number shows twice. */
    @Test fun readyPagesFillTheScreen() {
        val cat = Sensors.catalog(); val ram = SimAdapter({ 0 }).let { s -> (1..0x46).filter { s.value(it) != null }.toSet() }
        val oneBank = ram - setOf(0x08, 0x09, 0x18, 0x19, 0x3D); val diesel = setOf(0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x33, 0x42, 0x5C, 0x5E); val torque = ram + setOf(0x5C, 0x5E, 0x62, 0x63)
        for (sup in listOf(null, ram, oneBank, diesel, torque, setOf(0x0C))) for (p in Presets.starters + Presets.Page.PERFORMANCE) { val ws = Presets.page(p, sup, cat); if (ws.isEmpty()) continue
            for (land in listOf(false, true)) assertEquals("$p $land $sup", 288, ws.sumOf { it.cell(land).w * it.cell(land).h })
            val shown = ws.filter { it.kind != Kind.CHART }.flatMap { it.sensors }; assertEquals("$p", shown.size, shown.toSet().size) }
        fun on(p: Presets.Page, s: Set<Int>) = Presets.page(p, s, cat).flatMap { it.sensors }.toSet()
        assertTrue("calc.mpg" in on(Presets.Page.DRIVE, diesel)); assertTrue("0146" in on(Presets.Page.DRIVE, ram)); assertTrue("015C" in on(Presets.Page.TEMPS, diesel)); assertTrue("calc.hp" in on(Presets.Page.PERFORMANCE, torque))
        assertTrue(on(Presets.Page.DATA, ram).size >= 24); assertFalse("0108" in on(Presets.Page.FUEL, oneBank)); assertEquals("speed around engine speed", listOf("010D", "010C"), Presets.page(Presets.Page.DRIVE, ram, cat)[0].sensors); assertTrue("both banks on one chart", Presets.page(Presets.Page.FUEL, ram, cat).any { it.kind == Kind.CHART && it.sensors == listOf("0106", "0108") })
        fun lines(c: Map<String, dev.obdash.obd.Sensor>, vararg k: String) = dev.obdash.render.Lines.of(k.map { c.getValue(it) }).associate { it.name to it.cells.mapValues { x -> x.value.key } }
        assertEquals(mapOf("STFT" to mapOf(1 to "0106", 2 to "0108"), "O2 S1" to mapOf(1 to "0114.v", 2 to "0118.v"), "O2 S2" to mapOf(1 to "0115.v"), "RPM" to mapOf(0 to "010C")), lines(cat, "0106", "0108", "0114.v", "0115.v", "0118.v", "010C"))
        val four = Sensors.catalog(true); assertEquals(mapOf("O2 S1" to mapOf(1 to "0114.v", 2 to "0116.v")), lines(four, "0114.v", "0116.v"))
        assertEquals(listOf("0114.v", "0118.v"), Presets.page(Presets.Page.DATA, ram, cat).last().sensors); assertEquals(listOf("0114.v", "0116.v"), Presets.page(Presets.Page.DATA, setOf(0x0C, 0x14, 0x15, 0x16, 0x17), four).last().sensors)
    }
    @Test fun boostIsMeasuredNotGuessed() {
        assertEquals(-65.0, Sensors.derive("calc.boost") { mapOf("010B" to 35.0, "0133" to 100.0)[it] }!!, 0.0); assertEquals(40.0, Sensors.derive("calc.boost") { mapOf("010B" to 140.0, "0133" to 100.0)[it] }!!, 0.0)
        assertNull("no air pressure, no value", Sensors.derive("calc.boost") { mapOf("010B" to 35.0)[it] })
    }
    @Test fun vehiclesKeepTheirOwnSettings() {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); val s = Settings(c); val a = SavedAdapter("AA", "One", dev.obdash.bt.Radio.CLASSIC); s.adapter(a); s.protocol('6'); s.dashboard(7); s.speed(PollSpeed.FAST); s.dataLog(10); s.logged(setOf("0105")); s.learned(Tune(3), AdapterStats(9))
        s.newVehicle(2); s.useVehicle(2); assertEquals(a, s.now.adapter); assertNull(s.now.protocol); assertEquals(0L, s.now.lastDashboard); assertEquals(Tune(3), s.tune()); assertTrue(s.fit); assertEquals("shared", 10, s.now.dataLog); assertEquals(Presets.defaultLogged, s.now.logged)
        s.adapter(a.copy(address = "BB")); s.fit = false; assertEquals(PollSpeed.AUTO, s.now.speed); assertEquals(Tune(), s.tune())
        s.useVehicle(1); assertEquals(a, s.now.adapter); assertEquals('6', s.now.protocol); assertEquals(7L, s.now.lastDashboard); assertEquals(PollSpeed.FAST, s.now.speed); assertEquals(setOf("0105"), s.now.logged); assertEquals(AdapterStats(9), s.stats()); assertEquals(1L, Settings(c).now.vehicle)
        s.useVehicle(2); assertEquals("BB", Settings(c).now.adapter!!.address); s.useVehicle(1); s.dropVehicle(2); s.useVehicle(2); assertNull(s.now.adapter)
    }
    @Test fun recordingsAndFilesCarryTheVehiclesName() = runBlocking {
        val r = rec(); r.vehicle = "Ram 4.7L / work"; val s = db.dao().session(r.start())!!; assertEquals("Ram 4.7L / work", s.vehicle); assertTrue(Export.fileName(s, "csv"), Export.fileName(s, "csv").endsWith("-Ram-4.7L-work.csv")); assertFalse(Export.fileName(s.copy(vehicle = ""), "csv").contains("Ram"))
        db.dao().addAll(listOf(Dashboard.of("a", 0, emptyList()), Dashboard.of("b", 0, emptyList(), vehicle = 2))); assertEquals(listOf("b"), db.dao().dashboardsNow(2).map { it.name }); db.dao().deleteDashboards(2); assertEquals(listOf("a"), db.dao().dashboardsNow().map { it.name })
    }
    @Test fun updatingFrom02KeepsEverything() = runBlocking {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>(); c.deleteDatabase("old.db")
        // The tables exactly as 0.2 made them.
        c.openOrCreateDatabase("old.db", 0, null).use { o -> for (q in listOf("CREATE TABLE dashboards (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, position INTEGER NOT NULL, widgets TEXT NOT NULL)",
            "CREATE TABLE sessions (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, startedAt INTEGER NOT NULL, endedAt INTEGER, auto INTEGER NOT NULL, demo INTEGER NOT NULL, adapter TEXT NOT NULL, protocol TEXT NOT NULL, logEvery INTEGER NOT NULL DEFAULT 0, filedTo INTEGER NOT NULL DEFAULT 0, parts INTEGER NOT NULL DEFAULT 0, filed INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE samples (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId INTEGER NOT NULL, t INTEGER NOT NULL, sensor TEXT NOT NULL, value REAL NOT NULL, unit TEXT NOT NULL, FOREIGN KEY(sessionId) REFERENCES sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE)", "CREATE INDEX index_samples_sessionId_sensor_t ON samples (sessionId, sensor, t)",
            "CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId INTEGER NOT NULL, t INTEGER NOT NULL, kind TEXT NOT NULL, detail TEXT NOT NULL, FOREIGN KEY(sessionId) REFERENCES sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE)", "CREATE INDEX index_events_sessionId ON events (sessionId)",
            "CREATE TABLE scans (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, takenAt INTEGER NOT NULL, demo INTEGER NOT NULL, body TEXT NOT NULL)", "CREATE TABLE logfiles (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId INTEGER NOT NULL, name TEXT NOT NULL, uri TEXT NOT NULL, bytes INTEGER NOT NULL, createdAt INTEGER NOT NULL, uploaded INTEGER NOT NULL)",
            "CREATE TABLE runs (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, at INTEGER NOT NULL, demo INTEGER NOT NULL, zeroTo60 REAL, eighth REAL, eighthMph REAL, quarter REAL, quarterMph REAL)",
            "INSERT INTO dashboards (name, position, widgets) VALUES ('Ram 4.7L', 0, '[]')", "INSERT INTO sessions (startedAt, auto, demo, adapter, protocol) VALUES (5, 1, 0, 'x', 'y')", "INSERT INTO samples (sessionId, t, sensor, value, unit) VALUES (1, 3, '010C', 700, 'rpm')")) o.execSQL(q); o.version = 2 }
        val n = Db.open(c, "old.db"); assertEquals("Ram 4.7L" to 1L, n.dao().dashboardsNow(1).single().let { it.name to it.vehicle }); assertEquals("", n.dao().session(1)!!.vehicle); assertEquals(1, n.dao().page(1, 9, 0).size); n.close()
    }
    @Test fun lockedAndOverlappingMovesAreRefused() {
        val w = Presets.ram()[1].second; assertNull(Grid.place(w, w[0].id, Cell(0, 3, 12, 6), false))
        val one = listOf(w[0]); assertEquals(Cell(0, 18, 12, 6), Grid.place(one, w[0].id, Cell(-5, 99, 40, 6), false)!![0].portrait); assertEquals(w[0].landscape, Grid.place(one, w[0].id, Cell(0, 3, 6, 6), false)!![0].landscape)
        assertNull(Grid.place(listOf(w[0].copy(locked = true)), w[0].id, Cell(0, 3, 6, 6), false))
    }
}
