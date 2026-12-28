package dev.obdash

import dev.obdash.data.Vin
import dev.obdash.obd.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FinderTest {
    private fun start(page: String) = Finder.pages.indexOf(page) * 256

    @Test fun findsWhatAnswersAndKeepsNothingPrivate() = runTest {
        val clock = { testScheduler.currentTime }; val sim = SimAdapter(clock, 5, twoModules = true).apply { lacks = setOf(0x0D) }; val e = Engine(backgroundScope, clock); val f = Finder(e, clock); var saved = Search()
        val got = mutableListOf<Sample>(); backgroundScope.launch { e.events.collect { if (it is EngineEvent.Reading) got += it.sample } }
        e.show("p", setOf("010C")); e.start { sim }; advanceTimeBy(3000); val before = got.size
        val job = launch { f.search("KIND") { saved = it } }; while (f.state.value.search.at < 2 * (start("2219") + 256) && job.isActive) advanceTimeBy(500); job.cancel(); job.join()
        assertEquals(listOf("7E0", "7E1"), saved.modules); assertEquals("KIND", saved.kind); assertEquals(setOf("7E0/21", "7E1/21"), saved.off)
        assertEquals(setOf("7E0" to "221234", "7E0" to "22100A", "7E0" to "221017", "7E1" to "221940"), saved.hits.map { it.module to it.request }.toSet()); assertEquals(400L, saved.hits.first { it.request == "221234" }.value)
        assertEquals("the long one is counted, not kept", 1, saved.blocks); assertTrue("readings go on meanwhile", got.size > before + 100)
        assertTrue(sim.sent.none { it.startsWith("22F1") || it.startsWith("22F4") }); assertTrue(Finder.pages.none { it == "22F1" || it == "22F4" }); assertEquals(255, Finder.pages.toSet().size); assertTrue(sim.sent.all { it.isEmpty() || ReadOnly.allows(it) })
        // Oil pressure moves with the engine, the setting does not.
        advanceTimeBy(9000); f.recheck { saved = it }; assertTrue(saved.hits.first { it.request == "22100A" }.changed); assertFalse(saved.hits.first { it.request == "221017" }.changed)
        val at = saved.at; val again = launch { f.search("KIND") { saved = it } }; advanceTimeBy(3000); again.cancel(); again.join(); assertTrue("goes on where it stopped", saved.at in at + 1..at + 2000); assertEquals(4, saved.hits.size)
    }

    @Test fun stopsWhenItShould() = runTest {
        val clock = { testScheduler.currentTime }; val sim = SimAdapter(clock, 5); val e = Engine(backgroundScope, clock); val f = Finder(e, clock)
        e.start { sim }; advanceTimeBy(2000); sim.override = { if (it.startsWith("010D")) "7E803410D20" else null }
        f.search("") {}; assertTrue(f.state.value.note!!, "moving" in f.state.value.note!!); assertFalse(f.state.value.running); assertEquals(0, f.state.value.search.at)
        sim.engineOff = true; sim.override = { if (it.startsWith("010D")) "7E803410D00" else if (it == "ATRV") "11.4V" else null }
        f.search("") {}; assertTrue(f.state.value.note!!, "11.4" in f.state.value.note!!)
        // One request that hangs the link must not hold the search up forever.
        sim.engineOff = false; sim.override = { if (it.startsWith("010D")) "7E803410D00" else if (it.startsWith("221005")) { sim.drop(); "" } else null }
        repeat(3) { sim.linkUp = true; advanceTimeBy(20_000); f.search("") {} }; assertTrue("${f.state.value}", f.state.value.search.at > start("2210") + 5); assertEquals(Finder.TURN, f.state.value.search.skipped)
    }

    @Test fun silentVehicleIsNotSearchedForHours() = runTest {
        val clock = { testScheduler.currentTime }; val sim = SimAdapter(clock, 1).apply { lacks = setOf(0x0D); override = { if (it.startsWith("22") || it.startsWith("21")) "NO DATA" else null } }; val e = Engine(backgroundScope, clock); val f = Finder(e, clock)
        e.start { sim }; advanceTimeBy(2000); f.search("") {}; val s = f.state.value; assertTrue(s.search.done); assertTrue("Nothing extra" in s.note!!); assertTrue(sim.sent.count { it.startsWith("22") } < 1200)
    }

    @Test fun foundSensorsCanBeUsedAndShared() {
        for (n in 1..4) { val s = Hit("7E0", "221234", n, 1).sensor(3); assertNull(s.problem()); assertEquals((1L shl 8 * n) - 1.0, s.sensor().decode(IntArray(n) { 255 })!!, 0.0) }
        val l = listOf(Hit("7E0", "22100A", 1, 40).sensor(1).copy(name = "Oil \"pressure\", main", unit = "psi"), Hit("", "2110", 2, 0).sensor(2)); val (ok, bad) = CustomSensor.importTorque(CustomSensor.exportTorque(l), 1)
        assertTrue("$bad", bad.isEmpty()); assertEquals(l.map { it.copy(slow = false) }, ok)
        // Rarely read when only logged, so many of them fit.
        val p = Planner<String>(); var n = 0; for (t in 0L until 60_000L step 100) if (p.next(t, emptySet(), setOf("a"), { Pace.RARE }, 1).isNotEmpty()) { n++; p.asked(listOf("a"), t) }; assertEquals(6, n)
    }

    @Test fun kindNeverIdentifiesOneVehicle() {
        val v = "1M8GDM9AXKP042788"; assertEquals("1M8GDM9AK", Vin.kind(v)); assertEquals(Vin.year(v), Vin.year(Vin.kind(v).let { it.take(8) + "0" + it[8] + "0000000" })); assertEquals("", Vin.kind(null)); assertEquals("", Vin.kind("123")); assertNull(Vin.about(""))
    }
}
