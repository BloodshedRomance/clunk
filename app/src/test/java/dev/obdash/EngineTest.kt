package dev.obdash

import dev.obdash.obd.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EngineTest {
    private class Rig(s: TestScope, make: (() -> Long) -> SimAdapter) {
        val clock = { s.testScheduler.currentTime }; val sim = make(clock); val e = Engine(s.backgroundScope, clock); val ev = mutableListOf<EngineEvent>()
        init { s.backgroundScope.launch { e.events.collect { ev += it } } }
        fun samples(k: String) = ev.filterIsInstance<EngineEvent.Reading>().map { it.sample }.filter { it.key == k }
    }
    private val ram = setOf("010C", "0105", "0104", "0106", "0107", "0114.v", "0118.v", "calc.trim1", "013C")

    @Test fun connectsDiscoversAndReads() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(5000)
        val i = (r.e.link.value as Link.Connected).info
        assertEquals('6', i.protocol); assertTrue(0x3C in i.supported && 0x52 !in i.supported && 0x20 !in i.supported)
        for (k in ram) assertTrue(k, r.samples(k).isNotEmpty())
        assertTrue(r.samples("010C").size > 3 * r.samples("0105").size)
        assertTrue("batches PIDs", r.sim.sent.any { it.startsWith("01") && it.length > 6 })
        assertTrue(r.sim.sent.filter { it.isNotEmpty() }.all(ReadOnly::allows))
        val t = r.e.live; assertEquals(t.series("0106")!!.lastValue()!!.second + t.series("0107")!!.lastValue()!!.second, t.series("calc.trim1")!!.lastValue()!!.second, 8.0)
    }
    @Test fun olderProtocolsReadOneAtATime() = runTest {
        for (p in "1235") { val r = Rig(this) { SimAdapter(it, protocol = p) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(5000)
            assertTrue("$p", r.e.link.value is Link.Connected); assertTrue("$p", r.samples("0114.v").isNotEmpty()); assertTrue(r.sim.sent.none { it.startsWith("01") && it.length > 5 }); r.e.stop() }
    }
    @Test fun fallsBackWhenBatchesFail() = runTest {
        val r = Rig(this) { SimAdapter(it, multi = false) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(8000)
        for (k in ram) assertTrue(k, r.samples(k).isNotEmpty())
    }
    @Test fun goesBackToBatchesAfterAHiccup() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.speed = PollSpeed.NORMAL; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(5000)
        fun batches(from: Int) = r.sim.sent.drop(from).count { it.startsWith("01") && it.length > 5 }
        var bad = 2; r.sim.override = { if (it.startsWith("01") && it.length > 5 && bad > 0) { bad--; "NO DATA" } else null }; advanceTimeBy(1000)
        assertEquals(0, bad); var n = r.sim.sent.size; advanceTimeBy(1000); assertEquals("one at a time at first", 0, batches(n))
        advanceTimeBy(8000); n = r.sim.sent.size; advanceTimeBy(3000); assertTrue("then batches again", batches(n) > 10); assertTrue(r.ev.none { it is EngineEvent.Down })
    }
    @Test fun anAdapterWithoutBatchesIsRarelyAskedForThem() = runTest {
        val r = Rig(this) { SimAdapter(it, multi = false) }; r.e.speed = PollSpeed.NORMAL; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(60_000); val n = r.sim.sent.size; advanceTimeBy(120_000)
        val s = r.sim.sent.drop(n).filter { it.startsWith("01") }; assertTrue("${s.count { it.length > 5 }} of ${s.size}", s.count { it.length > 5 } <= 8); assertTrue(r.ev.none { it is EngineEvent.Down })
    }
    @Test fun anAdapterThatRestartsIsSetUpAgainAtOnce() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.speed = PollSpeed.NORMAL; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(5000)
        val resets = r.sim.sent.count { it == "ATZ" }; val n = r.samples("010C").size; var once = true
        r.sim.override = { if (once && it.startsWith("01")) { once = false; "\r\rELM327 v1.5" } else null }; advanceTimeBy(3000)
        assertFalse(once); assertEquals(resets + 1, r.sim.sent.count { it == "ATZ" }); assertTrue(r.e.link.value is Link.Connected); assertTrue(r.samples("010C").size > n + 3)
        assertTrue(r.ev.filterIsInstance<EngineEvent.Down>().single().why.contains("restarted by itself")); assertEquals(PollSpeed.NORMAL, r.e.speed)
    }
    @Test fun learnsThatAnAdapterFreezesOnBigRequests() = runTest {
        val r = Rig(this) { SimAdapter(it).apply { freezesAbove = 3 } }; val caps = mutableListOf<Int>(); r.e.onBatchCap = { caps += it }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(60_000)
        assertEquals(listOf(3), caps); assertEquals("only one freeze", 1, r.ev.count { it is EngineEvent.Down }); assertEquals("speed is not to blame", PollSpeed.FAST, r.e.speed)
        assertTrue(r.e.link.value is Link.Connected); val n = r.sim.sent.size; advanceTimeBy(5000); assertTrue(r.sim.sent.drop(n).any { it.length == 8 }); assertTrue(r.sim.sent.drop(n).none { it.length > 8 })
    }
    @Test fun aFreezeIsNoticedQuickly() = runTest {
        for ((above, limit) in listOf(3 to 2_500L, 0 to 4_500L)) { val r = Rig(this) { SimAdapter(it) }; r.e.speed = if (above == 3) PollSpeed.FAST else PollSpeed.NORMAL; r.e.show("p", setOf("010C")); r.e.start { r.sim }; advanceTimeBy(3000)
            assertTrue(r.e.link.value is Link.Connected); r.sim.freezesAbove = above; r.e.show("p", ram); val t0 = r.clock(); while (r.ev.none { it is EngineEvent.Down } && r.clock() - t0 < 20_000) advanceTimeBy(50)
            assertTrue("$above ${r.clock() - t0}", r.clock() - t0 < limit); r.e.stop() }
    }
    @Test fun gaugesStayQuickWhileEverythingIsLogged() = runTest {
        suspend fun rate(log: Boolean): Pair<Int, Int> { val r = Rig(this) { SimAdapter(it, latencyMs = 120) }; r.e.speed = PollSpeed.NORMAL; r.e.show("p", setOf("010C", "010D", "0106"))
            if (log) r.e.logged = Sensors.catalog().keys; r.e.start { r.sim }; advanceTimeBy(5000); val a = r.samples("010C").size; val b = r.samples("0115.v").size; advanceTimeBy(30_000); return (r.samples("010C").size - a to r.samples("0115.v").size - b).also { r.e.stop() } }
        val alone = rate(false); val logging = rate(true); assertTrue("$alone $logging", logging.first >= alone.first * 0.6); assertTrue("logging is not starved: $logging", logging.second >= 3)
    }
    @Test fun autoSpeedsUpOnAGoodAdapterAndRemembers() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.speed = PollSpeed.AUTO; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(20_000); assertEquals(1, r.e.tune.value.level)
        advanceTimeBy(100_000); assertEquals(4, r.e.tune.value.level); assertTrue(r.ev.none { it is EngineEvent.Down }); assertEquals(AdapterStats.Verdict.GOOD, r.e.stats.value.verdict); assertEquals(0, r.e.stats.value.errors)
        var bad = 3; r.sim.override = { if (it.startsWith("01") && bad > 0) { bad--; "<RX ERROR" } else null }; advanceTimeBy(2000); assertEquals(3, r.e.tune.value.level); assertEquals(3, r.e.stats.value.errors)
    }
    @Test fun autoStopsAtThreeWhenSixFreezes() = runTest {
        val r = Rig(this) { SimAdapter(it).apply { freezesAbove = 3 } }; r.e.speed = PollSpeed.AUTO; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(600_000)
        assertEquals(1, r.ev.count { it is EngineEvent.Down }); assertEquals(3, r.e.batchCap); assertEquals("learning the limit is not a fault", AdapterStats.Verdict.GOOD, r.e.stats.value.verdict); assertTrue(r.e.link.value is Link.Connected)
    }
    @Test fun turningTheKeyOffIsNotAnAdapterFault() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.speed = PollSpeed.AUTO; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(25_000)
        r.sim.ignition = false; advanceTimeBy(15_000); assertTrue(r.e.link.value is Link.NoVehicle); r.sim.ignition = true; advanceTimeBy(15_000); assertTrue(r.e.link.value is Link.Connected)
        assertEquals(0, r.e.stats.value.run { errors + drops + freezes + restarts }); assertEquals(1, r.e.tune.value.level)
    }
    @Test fun aStepThatKeepsLosingTheConnectionIsGivenUp() {
        val t = Tuner(); t.connected(0); t.clean(30_000, 6); assertEquals(2, t.tune.level); t.lost(40_000); assertEquals(Tune(1, 2, 1), t.tune)
        t.connected(41_000); t.clean(9_000_000, 6); assertEquals("not again today", 1, t.tune.level)
        val u = Tuner(t.tune); u.connected(0); u.clean(30_000, 6); assertEquals("once more another day", 2, u.tune.level); u.lost(31_000); assertEquals(2, u.tune.strikes)
        val v = Tuner(u.tune); v.connected(0); v.clean(9_000_000, 6); assertEquals(1, v.tune.level)
        val w = Tuner(); w.connected(0); w.lost(500_000); assertEquals("an ordinary drop is no strike", Tune(0, 99, 0), w.tune)
    }
    @Test fun believesTheEngineComputer() = runTest {
        val r = Rig(this) { SimAdapter(it, twoModules = true) }; r.e.show("p", setOf("010C")); r.e.start { r.sim }; advanceTimeBy(4000)
        assertTrue(r.samples("010C").isNotEmpty()); assertTrue(r.samples("010C").all { it.value < 5000 })
    }
    @Test fun unwantedAndUnsupportedAreNotAsked() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.show("p", setOf("0105", "0152")); r.e.start { r.sim }; advanceTimeBy(8000)
        assertTrue(r.samples("010C").isEmpty()); assertTrue(r.samples("0152").isEmpty()); assertTrue(r.samples("0105").size in 2..4)
        r.e.logged = setOf("010C"); advanceTimeBy(2000); assertTrue(r.samples("010C").isNotEmpty())
    }
    @Test fun reconnectsAfterADrop() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(5000)
        r.sim.drop(); advanceTimeBy(20_000); assertTrue(r.e.link.value is Link.Waiting || r.e.link.value is Link.Connecting)
        val n = r.samples("010C").size; val last = r.e.live.series("010C")!!.lastValue()!!
        advanceTimeBy(20_000); assertEquals("no readings invented while down", n, r.samples("010C").size); assertEquals(last, r.e.live.series("010C")!!.lastValue())
        r.sim.linkUp = true; advanceTimeBy(20_000)
        assertTrue(r.e.link.value is Link.Connected); assertTrue(r.samples("010C").size > n)
        assertEquals(1, r.ev.filterIsInstance<EngineEvent.Down>().size); assertEquals(2, r.ev.filterIsInstance<EngineEvent.Up>().size)
        assertTrue("gap marked", r.e.live.series("010C")!!.window(0, Long.MAX_VALUE).any { it.second.isNaN() })
    }
    @Test fun retryNowSkipsTheWait() = runTest {
        val r = Rig(this) { SimAdapter(it, linkUp = false) }; r.e.start { r.sim }; advanceTimeBy(60_000)
        r.sim.linkUp = true; while (r.e.link.value !is Link.Waiting) advanceTimeBy(100); r.e.retryNow(); advanceTimeBy(1500); assertTrue(r.e.link.value is Link.Connected)
    }
    @Test fun ignitionOffThenOn() = runTest {
        val r = Rig(this) { SimAdapter(it, ignition = false) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(4000)
        assertEquals(12.4, (r.e.link.value as Link.NoVehicle).volts!!, 0.0)
        r.sim.ignition = true; advanceTimeBy(8000); assertTrue(r.e.link.value is Link.Connected)
        r.sim.ignition = false; advanceTimeBy(12_000); assertTrue(r.e.link.value is Link.NoVehicle)
    }
    @Test fun slowerSpeedsRestTheAdapter() = runTest {
        for (s in PollSpeed.entries) { val st = s.step ?: continue; val r = Rig(this) { SimAdapter(it) }; r.e.speed = s; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(5000); val n = r.sim.sent.size; advanceTimeBy(10_000)
            val sent = r.sim.sent.drop(n).filter { it.startsWith("01") }; assertTrue(s.name, sent.all { (it.length - 2) / 2 <= st.batch })
            assertTrue("$s ${sent.size}", sent.size <= 10_000 / (25 + st.pauseMs) + 1); for (k in ram) assertTrue("$s $k", r.samples(k).isNotEmpty()); r.e.stop() }
    }
    @Test fun quickDropsSlowItDownButOneDoesNot() = runTest {
        val r = Rig(this) { SimAdapter(it) }; val told = mutableListOf<PollSpeed>(); r.e.onSlower = { told += it }; r.e.speed = PollSpeed.NORMAL; r.e.show("p", ram); r.e.start { r.sim }
        suspend fun dropAfter(ms: Long) { while (r.e.link.value !is Link.Connected) advanceTimeBy(100); advanceTimeBy(ms); r.sim.drop(); advanceTimeBy(200); r.sim.linkUp = true }
        dropAfter(3000); assertEquals(PollSpeed.NORMAL, r.e.speed); dropAfter(70_000); dropAfter(3000); assertEquals("a long connection starts the count again", PollSpeed.NORMAL, r.e.speed)
        dropAfter(3000); assertEquals(PollSpeed.GENTLE, r.e.speed); dropAfter(3000); dropAfter(3000); assertEquals(listOf(PollSpeed.GENTLE), told)
        assertTrue(r.ev.filterIsInstance<EngineEvent.Down>().first().why.contains(Regex("after 3 s and \\d+ requests at normal speed")))
    }
    @Test fun aShortHiccupIsNotADrop() = runTest {
        for (bad in listOf("NO DATA", "CAN ERROR")) { val r = Rig(this) { SimAdapter(it) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(5000)
            r.sim.override = { if (it.startsWith("01")) bad else null }; advanceTimeBy(8000); assertTrue(bad, r.e.link.value is Link.Connected)
            r.sim.override = null; val before = ram.associateWith { r.samples(it).size }; advanceTimeBy(6000)
            for (k in ram) assertTrue("$bad $k comes back", r.samples(k).size > before[k]!!); assertTrue(r.ev.none { it is EngineEvent.Down }); r.e.stop() }
    }
    @Test fun aLongSilenceIsADropAndReconnects() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(5000); val t0 = r.clock()
        r.sim.override = { if (it.startsWith("01")) "NO DATA" else null }; val resets = r.sim.sent.count { it == "ATZ" }; val asked = r.sim.sent.size
        while (r.ev.none { it is EngineEvent.Down } && r.clock() - t0 < 30_000) advanceTimeBy(100)
        assertTrue("${r.clock() - t0} ms", r.clock() - t0 in 9_500L..12_500L); assertTrue("does not hammer a silent vehicle", r.sim.sent.size - asked < 100)
        advanceTimeBy(1000); assertEquals(resets + 1, r.sim.sent.count { it == "ATZ" })
        r.sim.override = null; advanceTimeBy(8000); assertTrue(r.e.link.value is Link.Connected); assertEquals(1, r.ev.count { it is EngineEvent.Down })
    }
    @Test fun oneSensorThatNeverAnswersIsNotADrop() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.show("p", setOf("0105")); r.e.start { r.sim }; advanceTimeBy(2000)
        r.sim.override = { if (it.startsWith("0105")) "NO DATA" else null }; advanceTimeBy(60_000); assertTrue(r.e.link.value is Link.Connected); assertTrue(r.ev.none { it is EngineEvent.Down })
    }
    @Test fun adapterThatStopsAnsweringIsDropped() = runTest {
        val r = Rig(this) { SimAdapter(it, latencyMs = 25) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(4000)
        r.sim.linkUp = false; advanceTimeBy(4600); assertFalse(r.e.link.value is Link.Connected)
    }
    @Test fun notAnElm() = runTest {
        val r = Rig(this) { SimAdapter(it, identity = "HELLO") }; r.e.start { r.sim }; advanceTimeBy(500)
        assertTrue((r.e.link.value as Link.Waiting).why.contains("ELM327")); assertTrue(r.sim.sent.none { it == "0100" })
    }
    @Test fun garbageNeverBecomesAReading() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(3000)
        r.sim.override = { if (it.startsWith("01")) listOf("7E804410C", "BUFFER FULL", "7E8100A410CFFFF0444", "<RX ERROR")[(it.length + r.sim.sent.size) % 4] else null }
        val n = r.ev.count { it is EngineEvent.Reading }; advanceTimeBy(300); assertEquals(n, r.ev.count { it is EngineEvent.Reading })
    }
    @Test fun codeScan() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(3000)
        val c = r.e.scanCodes()
        assertEquals(listOf("P0430" to DtcKind.STORED, "P0300" to DtcKind.PENDING), c.codes.map { it.code to it.kind })
        assertTrue(DtcKind.PERMANENT in c.unanswered)
        val f = c.freezeFrames.single(); assertEquals("P0430", f.code); assertEquals(2180.0, f.values.first { it.first.key == "010C" }.second, 0.0)
        assertTrue(r.sim.sent.none { it == "04" }); val n = r.samples("010C").size; advanceTimeBy(1000); assertTrue(r.samples("010C").size > n)
    }
    @Test fun aRepeatedAnswerIsNotAnUnreadableOne() = runTest {
        // Word for word what a cheap "v2.1" adapter on a 2007 Ram sent back for 0A: its answer to 07 again.
        val r = Rig(this) { SimAdapter(it) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(3000); r.sim.override = { if (it == "0A" || it == "07") "7E80447010430" else null }
        val c = r.e.scanCodes(); assertEquals("no answer, which is normal before about 2010", c.unanswered[DtcKind.PERMANENT]); assertEquals(listOf(DtcKind.STORED, DtcKind.PENDING), c.codes.map { it.kind })
        var late = true; r.sim.override = { if (it == "0A") { if (late) { late = false; "7E80447010430" } else "7E8044A010430" } else null }
        val d = r.e.scanCodes(); assertEquals("a late answer is asked for again", "P0430", d.codes.single { it.kind == DtcKind.PERMANENT }.code); assertTrue(DtcKind.PERMANENT !in d.unanswered)
    }
    @Test fun aRepeatedAnswerNeverBecomesAReading() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.show("p", ram); r.e.start { r.sim }; advanceTimeBy(3000); r.sim.override = { if (it.startsWith("01")) "7E804410C0FA0\r7E803410D20" else null }
        advanceTimeBy(100); val n = r.ev.count { it is EngineEvent.Reading }; advanceTimeBy(3000); assertEquals(n, r.ev.count { it is EngineEvent.Reading })
    }
    @Test fun codeScanWhileDisconnectedFails() = runTest {
        val r = Rig(this) { SimAdapter(it, linkUp = false) }; r.e.start { r.sim }; advanceTimeBy(500)
        assertTrue(runCatching { r.e.scanCodes() }.isFailure)
    }

    /** Leaving the app and coming back used to leave every dial but the engine speed frozen. */
    @Test fun `a screen that comes back is read for again without asking`() = runTest {
        val r = Rig(this) { SimAdapter(it) }; r.e.show("p", setOf("0105")); r.e.start { r.sim }; advanceTimeBy(5000)
        fun coolant() = r.samples("0105").size
        assertTrue(coolant() > 0)
        r.e.present("p", false); advanceTimeBy(2000); val left = coolant(); advanceTimeBy(20_000); assertEquals(left, coolant())
        r.e.present("p", true); advanceTimeBy(20_000); assertTrue(coolant() > left); r.e.stop()
    }
}
