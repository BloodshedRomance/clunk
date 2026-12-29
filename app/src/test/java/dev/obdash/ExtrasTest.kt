package dev.obdash

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.obdash.data.*
import dev.obdash.obd.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.*
import java.io.IOException
import java.net.ServerSocket

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ExtrasTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var db: Db; private var now = 1_000_000L; private val wall0 = 1_798_000_000_000L
    @Before fun open() { db = Room.inMemoryDatabaseBuilder(ctx, Db::class.java).allowMainThreadQueries().build() }
    @After fun close() { db.close(); Sensors.setCustom(emptyList()) }
    private val files = linkedMapOf<String, String>(); private var broken = false
    private val sink = LogSink { n, b -> if (broken) throw IOException("disk full"); val w = StringWriter(); b(w); files[n] = w.toString(); n to w.buffer.length.toLong() }
    private fun rec() = Recorder(db.dao(), { now }, { wall0 + now })
    private fun log(r: Recorder) = DataLog(db.dao(), sink) { r.current.value?.let { it.id to now - it.startElapsed } }
    private suspend fun Recorder.put(k: String, v: Double) = on(EngineEvent.Reading(Sample(k, v, "u", now)))
    private fun rows() = files.values.flatMap { it.trim().lines().drop(1) }.filter { ",sample," in it }

    @Test fun dataLogWritesAFileEveryMinuteAndLosesNothing() = runBlocking {
        val r = rec(); val d = log(r); r.logEvery = 1; var n = 0
        repeat(150) { now += 1000; r.put("010C", 700.0 + it); n++; r.put("0142", 14.0); n++; r.tick(); d.tick(now) }
        assertTrue("starts by itself", r.current.value!!.auto); assertEquals(2, files.size); r.stop(); d.tick(now); assertEquals(3, files.size)
        val id = db.dao().unfiled(); assertTrue(id.isEmpty()); val saved = db.dao().sensors(1).sumOf { it.n }
        assertEquals("every saved reading is in exactly one file", saved, rows().size); assertEquals(saved, rows().toSet().size)
        assertTrue("keeps sensors nobody ticked", rows().any { ",0142," in it }); assertTrue(files.values.all { it.startsWith("time_utc,elapsed_s,") }); assertTrue(files.keys.first().endsWith("-part001.csv"))
        assertTrue(files.values.toList()[1].lines()[1].contains("continues")); assertTrue(files.values.last().contains(",stop,"))
    }
    @Test fun dataLogSurvivesAFullDiskAndBeingKilled() = runBlocking {
        val r = rec(); val d = log(r); r.logEvery = 1; r.start(); broken = true
        repeat(70) { now += 1000; r.put("010C", 1.0 + it); r.tick(); d.tick(now) }; assertTrue(files.isEmpty()); assertNotNull(d.problem.value)
        broken = false; now += 40_000; d.tick(now); assertEquals(1, files.size); assertNull(d.problem.value)
        now += 3600_000; val r2 = rec(); r2.recover(); log(r2).tick(now); assertEquals(70, rows().size); assertEquals(70, rows().toSet().size)
    }
    @Test fun dataLogCanBeSwitchedMidRecording() = runBlocking {
        val r = rec(); val d = log(r); r.start(); now += 1000; r.put("010C", 1.0); assertEquals(0, d.tick(now))
        r.setLog(5); now += 1000; r.put("0142", 2.0); r.setLog(0)!!.let { d.finish(it) }; assertEquals(1, files.size); assertEquals(2, rows().size); assertNotNull("the recording itself goes on", r.current.value)
        now += 400_000; assertEquals(0, d.tick(now))
    }
    @Test fun quietStretchesMakeNoEmptyFiles() = runBlocking {
        val r = rec(); val d = log(r); r.logEvery = 1; r.start(); now += 1000; r.put("010C", 1.0); r.tick(); now += 600_000; d.tick(now); now += 1000; r.put("010C", 2.0); r.stop(); d.tick(now); assertEquals(2, files.size)
    }

    private inner class Deleting(var stuck: Boolean = false) : LogSink {
        override suspend fun write(name: String, body: suspend (Writer) -> Unit) = sink.write(name, body)
        override suspend fun delete(uri: String) { if (stuck) throw SecurityException("no"); files.remove(uri) }
    }
    private suspend fun old(n: Int, name: String = "old", sent: Boolean = false) = repeat(n) { val f = "$name-$it"; files[f] = ""; db.dao().add(LogFile(sessionId = 1, name = f, uri = f, bytes = 1, createdAt = 1, uploaded = sent)) }
    @Test fun onlyTheNewestLogFilesAreKept() = runBlocking {
        val r = rec(); val d = DataLog(db.dao(), Deleting()) { r.current.value?.let { it.id to now - it.startElapsed } }; r.logEvery = 1; r.start()
        repeat(15 * 60 - 1) { now += 1000; r.put("010C", 1.0 + it); r.tick(); d.tick(now) }; r.stop(); d.tick(now)
        assertEquals(10, files.size); assertTrue(files.keys.last().endsWith("-part015.csv")); assertTrue(files.keys.first().endsWith("-part006.csv")); assertEquals(files.keys, db.dao().logFilesNow().map { it.name }.toSet())
        assertEquals("the recording keeps everything", 899, db.dao().sensors(1).sumOf { it.n })
    }
    @Test fun oldLogFilesGoAtStartAndDemoOnesCountApart() = runBlocking {
        old(12); old(12, "DEMO-old", true); DataLog(db.dao(), Deleting()) { null }.tick(now)
        assertEquals((2..11).map { "old-$it" } + (2..11).map { "DEMO-old-$it" }, files.keys.toList())
    }
    @Test fun unsentLogFilesWaitForUploadButNotForever() = runBlocking {
        old(5, "sent", true); old(120); DataLog(db.dao(), Deleting(), { true }) { null }.tick(now); assertEquals((20..119).map { "old-$it" }, files.keys.toList())
    }
    @Test fun aLogFileThatCannotBeDeletedIsTriedAgain() = runBlocking {
        val s = Deleting(true); old(11); val d = DataLog(db.dao(), s) { null }; d.tick(now); assertEquals(11, db.dao().logFilesNow().size); assertNull(d.problem.value)
        s.stuck = false; DataLog(db.dao(), s) { null }.tick(now); assertEquals(10, files.size)
    }

    @Test fun upgradeKeepsOldData() = runBlocking {
        val name = "old.db"; ctx.deleteDatabase(name); val s = Json.parseToJsonElement(File("schemas/dev.obdash.data.Db/1.json").readText()).jsonObject["database"]!!.jsonObject
        ctx.openOrCreateDatabase(name, 0, null).use { o ->
            for (e in s["entities"]!!.jsonArray.map { it.jsonObject }) { val t = e["tableName"]!!.jsonPrimitive.content
                fun q(j: JsonElement?): Unit = o.execSQL(j!!.jsonPrimitive.content.replace("\${TABLE_NAME}", t))
                q(e["createSql"]); e["indices"]?.jsonArray?.forEach { q(it.jsonObject["createSql"]) } }
            s["setupQueries"]!!.jsonArray.forEach { o.execSQL(it.jsonPrimitive.content) }; o.version = 1
            o.execSQL("INSERT INTO sessions (id, startedAt, endedAt, auto, demo, adapter, protocol) VALUES (7, 5, 6, 0, 0, 'a', 'p')"); o.execSQL("INSERT INTO samples (sessionId, t, sensor, value, unit) VALUES (7, 1, '010C', 700.0, 'rpm')")
            o.execSQL("INSERT INTO dashboards (name, position, widgets) VALUES ('Mine', 0, '[]')") }
        val n = Db.open(ctx, name); assertEquals("Mine", n.dao().dashboardsNow()[0].name); assertEquals(700.0, n.dao().series(7, "010C")[0].value, 0.0); assertEquals(0, n.dao().session(7)!!.logEvery); assertTrue(n.dao().unfiled().isEmpty()); n.close()
    }

    @Test fun clearingNeedsTheEngineOff() = runTest {
        val clock = { testScheduler.currentTime }; val sim = SimAdapter(clock); val e = Engine(backgroundScope, clock); e.start { sim }; advanceTimeBy(3000)
        assertNotNull(e.clearCodes()); assertTrue("04" !in sim.sent)
        sim.override = { if (it.startsWith("010C")) "NO DATA" else null }; assertNotNull("unknown counts as running", e.clearCodes()); assertTrue("04" !in sim.sent)
        sim.override = null; sim.engineOff = true; assertEquals(1, e.scanCodes().codes.count { it.kind == DtcKind.STORED }); assertNull(e.clearCodes()); assertEquals(1, sim.sent.count { it == "04" }); assertTrue(e.scanCodes().codes.isEmpty())
        sim.override = { if (it == "04") "NO DATA" else null }; assertTrue(e.clearCodes()!!.contains("did not answer"))
    }
    @Test fun readsReadinessMisfiresAndCatalystTests() = runTest {
        val clock = { testScheduler.currentTime }; val sim = SimAdapter(clock); val e = Engine(backgroundScope, clock); e.start { sim }; advanceTimeBy(3000); val h = e.health()
        assertTrue(h.readiness!!.milOn); assertEquals(1, h.readiness!!.codeCount); assertEquals(false, h.readiness!!.monitors.first { it.name == "Evaporative system" }.ready); assertTrue(h.readiness!!.monitors.first { it.name == "Catalyst" }.ready)
        assertEquals((1..8).toList(), h.misfires.map { it.cylinder }); assertEquals(14, h.misfires[3].thisCycle); assertEquals(6, h.misfires[3].tenCycleAverage); assertEquals(0, h.misfires[0].thisCycle)
        assertTrue(h.catalyst[1]!![0].passed); assertFalse(h.catalyst[2]!![0].passed)
        sim.override = { if (it.startsWith("06")) "NO DATA" else null }; val none = e.health(); assertTrue(none.misfires.isEmpty()); assertNotNull(none.misfireNote)
        val txt = Export.report(e.scanCodes(), false, null, none); assertTrue(txt.contains("Misfires counted by the vehicle\n  Unknown")); assertTrue(Export.report(e.scanCodes(), false, null, h).contains("Cylinder 4: 14 this drive"))
        val old = SimAdapter(clock, protocol = '2'); val e2 = Engine(backgroundScope, clock); e2.start { old }; advanceTimeBy(5000); assertNotNull(e2.health().readiness); assertTrue(old.sent.none { it.startsWith("06") })
    }

    @Test fun formulas() {
        fun f(s: String, vararg d: Int) = Formula(s).eval(d)
        assertEquals(0.0, f("(A*256+B)/10-40", 1, 0x90)!!, 1e-9); assertEquals(-1.0, f("signed(a)", 255)!!, 0.0); assertEquals(7.0, f("1+2*3")!!, 0.0); assertEquals(-3.0, f("-A+2", 5)!!, 0.0)
        assertNull("missing byte", f("A+C", 1, 2)); assertNull("divide by zero", f("A/B", 1, 0)); for (bad in listOf("", "A+", "(A", "A B C", "foo(A)", "A**2", "A;B")) assertTrue(bad, runCatching { Formula(bad) }.isFailure)
    }
    @Test fun importsTorqueLists() {
        val (ok, bad) = CustomSensor.importTorque("Name,ShortName,ModeAndPID,Equation,Min Value,Max Value,Units,Header\n\"Trans, temp\",TFT,221234,(A*256+B)/10,0,200,C,7E1\nClear,X,04,A,0,1,,\nWrite,X,2E1234,A,0,1,,7E0\nMaths,X,221235,LOG10(A),0,1,,\n", 5)
        assertEquals(1, ok.size); assertEquals("Trans, temp", ok[0].name); assertEquals("7E1", ok[0].module); assertEquals(5L, ok[0].id); assertEquals(3, bad.size)
    }
    @Test fun readsACustomSensorAndRestoresTheAddress() = runTest {
        val clock = { testScheduler.currentTime }; val s = CustomSensor(1, "Trans temp", "TFT", "221234", "(A*256+B)/10", "°C", module = "7E0"); Sensors.setCustom(listOf(s)); val sim = SimAdapter(clock); val e = Engine(backgroundScope, clock); val got = mutableListOf<Sample>()
        backgroundScope.launch { e.events.collect { if (it is EngineEvent.Reading) got += it.sample } }; e.show("p", setOf(s.key, "010C")); e.start { sim }; advanceTimeBy(6000)
        assertEquals(40.0, got.first { it.key == s.key }.value, 0.0); assertTrue(got.count { it.key == "010C" } > 20); val i = sim.sent.indexOf("ATSH7E0"); assertEquals(listOf("221234", "ATSH7DF"), sim.sent.subList(i + 1, i + 3))
    }

    @Test fun nothingIsEstimated() {
        val cat = Sensors.catalog(); val ram = setOf(0x0C, 0x0D, 0x10); for (k in listOf("calc.mpg", "calc.hp", "calc.torque")) { assertFalse(k, cat[k]!!.availableOn(ram, cat)); assertTrue(cat[k]!!.availableOn(ram + setOf(0x5E, 0x62, 0x63), cat)) }
        fun d(k: String, vararg p: Pair<String, Double>) = Sensors.derive(k) { p.toMap()[it] }
        assertEquals(23.52, d("calc.mpg", "010D" to 100.0, "015E" to 10.0)!!, 0.01); assertNull("standing still", d("calc.mpg", "010D" to 0.0, "015E" to 2.0)); assertNull(d("calc.mpg", "010D" to 100.0)); assertEquals(210.7, d("calc.hp", "0162" to 50.0, "0163" to 500.0, "010C" to 6000.0)!!, 0.2)
    }
    @Test fun timesARun() {
        val t = PerformanceTimer(); var c = 0L; val a = 3.0 /* m/s² */; var out: Run? = null; t.add(c, 0.0)
        while (out == null && c < 60_000) { c += 100; out = t.add(c, a * c / 1000 * 3.6) }
        assertEquals(26.8224 / a, out!!.zeroTo60!!, 0.02); assertEquals(Math.sqrt(2 * 402.336 / a), out!!.quarter!!, 0.05); assertEquals(Math.sqrt(2 * 402.336 * a) * 2.23694, out!!.quarterMph!!, 0.5); assertNull(t.add(c + 100, 200.0))
        val g = PerformanceTimer(); g.add(0, 0.0); g.add(100, 5.0); assertNull(g.add(5000, 100.0)); assertEquals("a dropout ends it", PerformanceTimer.State.MOVING, g.state)
    }
    @Test fun alarmsWaitAndDoNotNag() { val a = Alarms(); val hits = (0L..70_000L step 500).filter { a.check("x", true, it) }; assertEquals(listOf(2000L, 32_000L, 62_000L), hits); assertFalse(a.check("x", false, 70_500)); assertFalse(a.check("x", true, 71_000)) }

    @Test fun warningSoundsAreShortAndNotTooLoud() {
        for (t in dev.obdash.service.Tone.entries) { val d = t.pcm(); val ms = d.size * 1000 / dev.obdash.service.Tone.RATE; assertTrue("$t $ms", ms in 300..1000)
            assertTrue(t.name, d.maxOf { Math.abs(it.toInt()) } in 20_000..27_000); assertEquals("no click", 0, d.first().toInt()); assertTrue(Math.abs(d.last().toInt()) < 300) }
        assertEquals(0f, dev.obdash.service.Beeper.gain(0), 0f); assertEquals(0.25f, dev.obdash.service.Beeper.gain(50), 0.001f); assertEquals(1f, dev.obdash.service.Beeper.gain(150), 0f)
        ctx.getSharedPreferences("settings", 0).edit().clear().commit(); val s = Settings(ctx); assertEquals(50, s.now.warnVolume); assertEquals("BEEPS", s.now.warnSound); s.warnVolume(130); assertEquals(100, Settings(ctx).now.warnVolume)
    }
    @Test fun endingARecordingForAnAdapterChangeLetsItStartAgain() = runBlocking {
        for (byUser in listOf(true, false)) { val r = rec(); r.logEvery = 1; repeat(6) { now += 1000; r.put("010C", 700.0) }; assertNotNull(r.current.value); r.stop(byUser); repeat(6) { now += 1000; r.put("010C", 700.0) }
            assertEquals(!byUser, r.current.value != null); r.stop() }
    }
    @Test fun readsAVinOnNewAndOldVehicles() = runTest {
        val clock = { testScheduler.currentTime }
        for (p in "6135") { val sim = SimAdapter(clock, protocol = p); val e = Engine(backgroundScope, clock); e.start { sim }; advanceTimeBy(5000); assertEquals("$p", "1M8GDM9AXKP042788", e.readVin()); sim.vin = ""; assertNull(e.readVin()); assertTrue(e.link.value is Link.Connected); e.stop() }
    }
    @Test fun vinRules() {
        assertNull(Vin.problem("1M8GDM9AXKP042788")); for (b in listOf("1M8GDM9AXKP04278", "1M8GDM9AXKP042789", "1M8GDM9AXKPO42788", "")) assertNotNull(b, Vin.problem(b))
        assertEquals(1989, Vin.year("1M8GDM9AXKP042788")); assertEquals("1D7", "2007 Dodge", Vin.summary("1D7HA18N07J000000")); assertNull("not standardized outside North America", Vin.year("WBA00000000000000")); assertEquals("1M8GDM9AXKP042788", Vin.clean(" 1m8gdm9a-xkp042788 "))
        val body = """{"Results":[{"Make":"DODGE","Model":"Ram","Series":"1500","ModelYear":"2007","DisplacementL":"4.7","EngineCylinders":"8","EngineConfiguration":"V-Shaped","FuelTypePrimary":"Gasoline","FuelTypeSecondary":"","BodyClass":"Pickup"}]}"""
        val v = VinLookup.read("1M8GDM9AXKP042788", body)!!; assertEquals("2007 Dodge Ram 1500 4.7L", v.name); assertEquals("V8, Gasoline, Pickup", v.details)
        assertNull(VinLookup.read("x", """{"Results":[{"Make":""}]}""")); assertNull(VinLookup.read("x", """{"Results":[]}"""))
        val s = VehicleStore(ctx, "test"); s.update(1) { v }; assertTrue(s.saved); assertEquals(listOf(v), VehicleStore(ctx, "test").flow.value); assertEquals(2, s.add("Van")); s.remove(1); assertEquals(listOf("Van"), VehicleStore(ctx, "test").flow.value.map { it.name })
        assertTrue(File("src/main/res/xml/extraction.xml").readText().substringBefore("</cloud-backup>").contains("vehicle.xml"))
    }
    @Test fun recallsAreListedToCheckNeverAsCertain() {
        fun row(c: String, park: Boolean = false, d: String = "24/05/2016") = """{"NHTSACampaignNumber":"$c","parkIt":$park,"parkOutSide":false,"ReportReceivedDate":"$d","Component":"AIR BAGS:FRONTAL","Summary":"s","Consequence":"a\r\n b","Remedy":"free"}"""
        fun body(vararg r: String) = """{"Count":${r.size},"results":[${r.joinToString(",")}]}"""
        val car = VinLookup.read("x", """{"Results":[{"Make":"DODGE","Model":"Ram","Series":"DR (1500)","ModelYear":"2007"}]}""")!!; assertEquals(Model("DODGE", listOf("Ram 1500", "Ram"), "2007"), car.model); assertNull(car.recalls)
        assertEquals(listOf("F-150"), VinLookup.read("x", """{"Results":[{"Make":"FORD","Model":"F-150","ModelYear":"2015"}]}""")!!.model!!.names)
        val asked = mutableListOf<String>(); val l = Recalls.find(car.model!!) { u -> asked += u; if ("1500" in u) 200 to body(row("15V313000", d = "01/02/2017"), row("16V352000", true), row("07E104000")) else 200 to body(row("15V313000"), row("07V413000", d = "02/09/2007")) }!!
        assertEquals("worst first, no parts sold separately, none twice", listOf("16V352000", "15V313000", "07V413000"), l.map { it.campaign }); assertEquals("2016-05-24", l[0].date); assertEquals("a b", l[0].problem); assertTrue(l[0].doNotDrive)
        assertTrue(asked[0], asked[0].endsWith("make=DODGE&model=Ram%201500&modelYear=2007"))
        assertNull("an unknown name is not a clean bill", Recalls.find(car.model!!) { 400 to "" }); assertEquals(emptyList<Recall>(), Recalls.find(car.model!!) { 200 to body() }); assertTrue(runCatching { Recalls.find(car.model!!) { 503 to "" } }.exceptionOrNull() is java.io.IOException)
        val old = car.copy(id = 2, name = "Van", recalls = l, checked = 5, settled = setOf("x")); assertEquals(old, old.withVin("x")); assertEquals("another VIN keeps only the entry itself", Vehicle("y", "Van", id = 2), old.withVin("y"))
        val none = car.copy(recalls = l).cleared(9); assertEquals(0, none.openRecalls.size); assertEquals("one listed later still turns up", 1, none.copy(recalls = l + l[0].copy(campaign = "27V001000")).openRecalls.size)
        assertEquals("https://www.nhtsa.gov/recalls?vymm=1M8GDM9AXKP042788", Recalls.page("1M8GDM9AXKP042788")); assertEquals("https://www.nhtsa.gov/recalls", Recalls.page(""))
        val s = VehicleStore(ctx, "recalls"); s.update(1) { car.copy(recalls = l, settled = setOf("16V352000")) }; assertEquals(2, VehicleStore(ctx, "recalls").get(1)!!.openRecalls.size)
    }
    @Test fun uploadCountsOnlyARealSuccess() {
        for ((code, ok) in listOf("200 OK" to true, "500 Oops" to false, "302 Found" to false)) ServerSocket(0).use { s -> val got = StringBuilder()
            val th = Thread { s.accept().use { k -> val i = k.getInputStream(); while (!got.endsWith("a,b\n1,2\n")) { val c = i.read(); if (c < 0) break; got.append(c.toChar()) }; k.getOutputStream().write("HTTP/1.1 $code\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) } }.apply { start() }
            val r = runCatching { Upload.send("http://127.0.0.1:${s.localPort}/up", "f.csv", 8) { "a,b\n1,2\n".byteInputStream() } }; th.join(5000); assertEquals(code, ok, r.isSuccess); assertTrue(got.contains("X-File-Name: f.csv")) }
        assertNull(Upload.problem("http://192.168.1.2:80/x")); for (b in listOf("ftp://x/y", "192.168.1.2", "http://", "file:///etc")) assertNotNull(b, Upload.problem(b))
        assertNull(Upload.problem("https://logs.example.com/x", false)); for (b in listOf("http://192.168.1.2:80/x", "HTTP://logs.example.com", "ftp://x/y", "https://")) assertNotNull(b, Upload.problem(b, false))
    }

    @Test fun reportNumbersAreRight() {
        val x = listOf(0L to 1000.0, 1000L to 2000.0); assertEquals(listOf(Triple(500L, 1000.0, 5.0), Triple(1200L, 2000.0, 6.0)), Analysis.pair(x, listOf(500L to 5.0, 1200L to 6.0, 9000L to 7.0), 1500))
        val t = (0L until 100).map { it * 100 }; val m = Analysis.map(t.map { it to 750.0 }, t.map { it to if (it < 5000) 25.0 else 45.0 }, t.map { it to if (it < 5000) 4.0 else -2.0 }, 500.0, 10.0)!!
        assertEquals(500.0, m.x0, 0.0); assertEquals(20.0, m.y0, 0.0); assertEquals(3, m.rows.size); assertEquals(4.0, m.rows[0][0]!!.mean, 0.0); assertNull("no readings, no number", m.rows[1][0]); assertEquals(-2.0, m.rows[2][0]!!.mean, 0.0)
        val s = Analysis.stat(listOf(0L to 1.0, 100L to 3.0, 60_000L to 5.0))!!; assertEquals(3.0, s.mean, 0.0); assertEquals(10.0, s.perSecond, 0.01); assertNull(Analysis.stat(emptyList()))
    }
}
