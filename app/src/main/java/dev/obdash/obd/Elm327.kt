package dev.obdash.obd

import kotlinx.coroutines.delay
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withTimeout
import java.io.IOException

/** A byte pipe to the adapter. Classic Bluetooth, BLE and the simulator all look like this. */
interface Transport {
    val label: String
    /** Text received from the adapter. Closed (with a cause) when the link drops. */
    val incoming: Channel<String>
    suspend fun open()
    suspend fun send(text: String)
    fun close()
}

open class LinkLost(message: String, cause: Throwable? = null) : IOException(message, cause)
/** Bluetooth is still there but the adapter no longer reacts at all. */
class AdapterFroze(cause: Throwable) : LinkLost("Adapter stopped answering", cause)
/** The adapter lost power for a moment: it announced itself without being asked and has forgotten its settings. */
class AdapterRestarted : IOException("Adapter restarted by itself, check that it sits firmly")
class NotAnElm(message: String) : IOException(message)

/**
 * The commands ordinary code can send. Everything here reads; actuator tests (08) and anything that writes to a
 * module are absent, and [Elm327.command] refuses them. Clearing codes (04) has its own guarded method.
 */
object ReadOnly {
    private val at = Regex("AT(Z|E0|L0|S0|H1|AT1|CAF1|I|DPN|RV|SPA?[0-9A-C]|SH7(DF|E[0-7]))")
    private val obd = Regex("01([0-9A-F]{2}){1,6}1?|02[0-9A-F]{4}|03|07|0A|06[0-9A-F]{2}|21[0-9A-F]{2}1?|22[0-9A-F]{4}1?|0902")
    fun allows(cmd: String) = at.matches(cmd) || obd.matches(cmd)
}

data class AdapterInfo(val id: String, val protocol: Char, val ecus: Map<String, Set<Int>>) {
    val isCan get() = protocol in "6789ABC"
    val supported: Set<Int> get() = ecus.values.flatten().toSet()
    val fourBanks get() = 0x1D in supported && 0x13 !in supported
    /** The module to believe when several answer: the lowest address, which is the engine computer. */
    fun ecuFor(pid: Int): String? = ecus.filter { pid in it.value }.keys.minOrNull()
    val protocolName get() = when (protocol) {
        '1' -> "J1850 PWM"; '2' -> "J1850 VPW"; '3' -> "ISO 9141-2"; '4', '5' -> "ISO 14230 KWP"
        '6' -> "CAN 11-bit 500k"; '7' -> "CAN 29-bit 500k"; '8' -> "CAN 11-bit 250k"; '9' -> "CAN 29-bit 250k"
        else -> "Protocol $protocol"
    }
}

data class CodeScan(
    val codes: List<Dtc>, val freezeFrames: List<FreezeFrame>,
    /** Kinds the vehicle did not answer. These must not be shown as "no codes". */
    val unanswered: Map<DtcKind, String>, val freezeProblem: String?, val takenAt: Long,
)

/** How hard the adapter is worked. Some cheap ones drop Bluetooth when asked for a lot without a pause. */
enum class PollSpeed(val label: String, val step: Step?) { /** Finds its own speed, see [Tuner]. */ AUTO("Auto", null), GENTLE("Gentle", Step(1, 150)), NORMAL("Normal", Step(3, 100)), FAST("Fast", Step(6, 0));
    val slower get() = when (this) { FAST -> NORMAL; NORMAL -> GENTLE; else -> null } }

class Elm327(private val t: Transport) {
    /** Rest between an answer and the next request. */
    @Volatile var pauseMs = 0L
    var requests = 0; private set
    /** How many sensors the latest reading request asked for. */
    var lastBatch = 0; private set
    /** The largest request this adapter has answered since connecting. */
    var provenBatch = 0; private set
    private val buf = StringBuilder()
    var protocol: Char = '0'; private set
    var adapterId = ""; private set
    private var multiFails = 0
    /** Single requests still to make before batches are tried again, and how many the next failure costs. */
    private var singlesLeft = 0
    private var penalty = FIRST_PENALTY
    private var suffixOk = true

    suspend fun command(cmd: String, timeoutMs: Long = 4000, lateMs: Long = 6000): String {
        require(ReadOnly.allows(cmd)) { "Blocked: $cmd is not a read command" }
        return send(cmd, timeoutMs, lateMs)
    }

    private suspend fun send(cmd: String, timeoutMs: Long, lateMs: Long = 6000): String {
        if (pauseMs > 0) delay(pauseMs)
        requests++
        while (true) { val r = t.incoming.tryReceive(); if (r.isClosed) throw LinkLost("Link closed", r.exceptionOrNull()); if (r.isFailure) break }
        buf.clear()
        t.send(cmd + "\r")
        return try {
            readPrompt(timeoutMs).also { if (cmd != "ATZ" && cmd != "ATI" && "ELM327" in it.uppercase()) throw AdapterRestarted() }
        } catch (e: TimeoutCancellationException) {
            // Stop whatever it is doing and swallow the late answer, so it cannot be taken for the next one.
            t.send("\r")
            try { readPrompt(lateMs) } catch (e2: TimeoutCancellationException) { throw AdapterFroze(e2) }
            "STOPPED"
        }
    }

    private suspend fun readPrompt(timeoutMs: Long): String = withTimeout(timeoutMs) {
        while ('>' !in buf) {
            try { buf.append(t.incoming.receive()) } catch (e: ClosedReceiveChannelException) { throw LinkLost("Link closed", e) }
        }
        val i = buf.indexOf(">"); val s = buf.substring(0, i); buf.delete(0, i + 1); s
    }

    /** Resets the adapter and applies settings. Throws [NotAnElm] if whatever answered is not an ELM327. */
    suspend fun reset() {
        var id = command("ATZ", 6000)
        if ("ELM" !in id.uppercase()) id = command("ATI")
        if ("ELM" !in id.uppercase()) throw NotAnElm("Device did not identify as an ELM327: " + Parser.lines(id).joinToString(" ").take(40))
        adapterId = Parser.lines(id).last { "ELM" in it.uppercase() }
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH1", "ATCAF1", "ATAT1")) command(c)
    }

    /** Finds the protocol and every module's supported PIDs. Returns null with [problem] set if the vehicle is silent. */
    var problem = ""; private set
    suspend fun discover(savedProtocol: Char?): AdapterInfo? {
        // "SPA6" tries the remembered protocol first but still searches the rest if it fails.
        val sp = if (savedProtocol != null && savedProtocol in "123456789ABC") "ATSPA$savedProtocol" else "ATSP0"
        if ("OK" !in command(sp).uppercase()) command("ATSP0")
        val raw = command("0100", 20_000)
        val dpn = Parser.lines(command("ATDPN")).lastOrNull().orEmpty().uppercase()
        protocol = dpn.lastOrNull() ?: '0'
        when (val r = Parser.parse(raw, protocol, "0100")) {
            is Reply.Data -> {
                val ecus = mutableMapOf<String, MutableSet<Int>>()
                fun add(base: Int, ms: List<EcuMessage>) = ms.forEach { m ->
                    Parser.pids(m)[base]?.let { ecus.getOrPut(m.ecu) { mutableSetOf() } += Parser.supported(base, it) }
                }
                add(0, r.messages)
                if (ecus.isEmpty()) { problem = "Unreadable reply from vehicle"; return null }
                var base = 0x20
                while (base <= 0xC0 && ecus.values.any { base in it }) {
                    val cmd = "01%02X".format(base)
                    (Parser.parse(command(cmd), protocol, cmd) as? Reply.Data)?.let { add(base, it.messages) }
                    base += 0x20
                }
                return AdapterInfo(adapterId, protocol, ecus.mapValues { (_, v) -> v.filter { it % 0x20 != 0 }.toSet() })
            }
            is Reply.BusError -> problem = "Vehicle not responding"
            Reply.NoData -> problem = "Vehicle not responding"
            is Reply.Rejected -> problem = "Vehicle refused the request"
            is Reply.Garbled -> problem = "Unreadable reply from vehicle"
        }
        return null
    }

    suspend fun batteryVolts(): Double? =
        Regex("([0-9]{1,2}\\.[0-9])V?").find(command("ATRV"))?.groupValues?.get(1)?.toDoubleOrNull()

    fun maxBatch(info: AdapterInfo) = if (info.isCan && singlesLeft == 0) 6 else 1

    /** Reads PIDs. Missing ones are simply absent from the map. */
    suspend fun read(pids: List<Int>, info: AdapterInfo): Pair<Map<Int, IntArray>, Reply> {
        val oneEcu = info.ecus.size == 1; lastBatch = pids.size
        // A trailing 1 tells the adapter to stop listening after one frame instead of waiting out its timer.
        val suffix = if (pids.size == 1 && oneEcu && suffixOk) "1" else ""
        val cmd = "01" + pids.joinToString("") { "%02X".format(it) } + suffix
        // Readings normally take a fraction of a second, so a freeze shows long before the general limit. A bigger request
        // than it has ever answered is the likeliest cause of one, and gets the least patience.
        val (wait, late) = if (!info.isCan) 3000L to 3000L else if (pids.size > 3 && pids.size > provenBatch) 1000L to 1000L else 1500L to 2500L
        val reply = Parser.parse(command(cmd, wait, late), info.protocol, cmd).let { r ->
            // Anything in it that was not asked for means it is an old answer, so none of it may pass for a new reading.
            if (r is Reply.Data && r.messages.any { m -> Parser.pids(m).keys.any { it !in pids } }) Reply.Garbled(Parser.OTHER) else r }
        val out = mutableMapOf<Int, IntArray>()
        if (reply is Reply.Data) for (m in reply.messages) for ((p, d) in Parser.pids(m))
            if (p in pids && info.ecuFor(p) == m.ecu) out[p] = d
        if (suffix.isNotEmpty() && (reply is Reply.Rejected || reply is Reply.Garbled)) suffixOk = false
        // Two bad batches in a row may be an adapter that cannot do them, or just a hiccup. So go one at a time for a while
        // and try again, waiting longer each time it keeps failing.
        if (pids.size > 1) {
            if (out.size == pids.size) { provenBatch = maxOf(provenBatch, pids.size); multiFails = 0; penalty = FIRST_PENALTY }
            else if (++multiFails >= 2) { multiFails = 0; singlesLeft = penalty; penalty = minOf(penalty * 2, MAX_PENALTY) }
        } else if (singlesLeft > 0) singlesLeft--
        return out to reply
    }

    private companion object { const val FIRST_PENALTY = 30; const val MAX_PENALTY = 960 }

    /** Some cheap adapters repeat their last answer when the vehicle gives none. If asking again brings the same, that is what happened. */
    private suspend fun askCodes(k: DtcKind, info: AdapterInfo): Reply {
        suspend fun ask() = Parser.parse(command(k.mode, 8000), info.protocol, k.mode)
        val other = Reply.Garbled(Parser.OTHER); val r = ask()
        return if (r != other) r else ask().let { if (it == other) Reply.NoData else it }
    }
    private fun old(k: DtcKind) = if (k == DtcKind.PERMANENT) ", which is normal before about 2010" else ""

    suspend fun scanCodes(info: AdapterInfo, now: Long): CodeScan {
        val codes = mutableListOf<Dtc>(); val un = linkedMapOf<DtcKind, String>()
        for (k in DtcKind.entries) when (val r = askCodes(k, info)) {
            is Reply.Data -> r.messages.forEach { codes += Dtcs.codes(it, k, info.isCan) }
            Reply.NoData -> un[k] = "no answer" + old(k)
            is Reply.Rejected -> un[k] = "not supported by this vehicle" + old(k)
            is Reply.BusError -> un[k] = "vehicle not responding"
            is Reply.Garbled -> un[k] = "unreadable reply"
        }
        val frames = mutableListOf<FreezeFrame>(); var fp: String? = null
        when (val r = Parser.parse(command("020200"), info.protocol, "020200")) {
            is Reply.Data -> for (m in r.messages) {
                val b = m.bytes
                if (b.size < 5 || b[1] != 2) { fp = "unreadable reply"; continue }
                if (b[3] == 0 && b[4] == 0) continue
                frames += FreezeFrame(Dtcs.decode(b[3], b[4]), m.ecu, freezeValues(m.ecu, info))
            }
            Reply.NoData -> fp = "no answer"
            is Reply.Rejected -> fp = "not supported by this vehicle"
            is Reply.BusError -> fp = "vehicle not responding"
            is Reply.Garbled -> fp = "unreadable reply"
        }
        return CodeScan(codes.distinct(), frames, un, fp, now)
    }

    private suspend fun freeze(pid: Int, ecu: String, info: AdapterInfo): IntArray? {
        val cmd = "02%02X00".format(pid)
        val r = Parser.parse(command(cmd), info.protocol, cmd) as? Reply.Data ?: return null
        val b = r.messages.firstOrNull { it.ecu == ecu && it.bytes.size > 3 && it.bytes[1] == pid }?.bytes ?: return null
        val n = Sensors.lengths[pid] ?: return null
        return if (b.size >= 3 + n) b.copyOfRange(3, 3 + n) else null
    }

    private suspend fun freezeValues(ecu: String, info: AdapterInfo): List<Pair<Sensor, Double>> {
        val have = mutableSetOf<Int>()
        for (base in listOf(0, 0x20, 0x40)) { val d = freeze(base, ecu, info) ?: break; have += Parser.supported(base, d); if (base + 0x20 !in have) break }
        val cat = Sensors.catalog(info.fourBanks).values.filter { it.pid in have }
        val out = mutableListOf<Pair<Sensor, Double>>()
        for ((pid, ss) in cat.groupBy { it.pid!! }) { val d = freeze(pid, ecu, info) ?: continue; ss.forEach { s -> s.decode(d)?.let { out += s to it } } }
        return out
    }

    /** The vehicle's VIN, or null if it does not report one. Newer vehicles send it whole, older ones four characters at a time. */
    suspend fun readVin(info: AdapterInfo): String? {
        val r = Parser.parse(command("0902", 8000), info.protocol, "0902") as? Reply.Data ?: return null
        for ((_, ms) in r.messages.filter { it.bytes.size > 3 && it.bytes[1] == 2 }.groupBy { it.ecu }.toSortedMap()) {
            val parts = if (info.isCan) ms.take(1) else ms.distinctBy { it.bytes[2] }.sortedBy { it.bytes[2] }
            if (!info.isCan && parts.map { it.bytes[2] } != (1..5).toList()) continue
            val s = parts.flatMap { it.bytes.drop(3) }.filter { it in 0x30..0x5A }.joinToString("") { it.toChar().toString() }
            if (s.length == 17) return s
        }
        return null
    }

    /** One vehicle-specific value, or null. Leaves the adapter addressing everyone again, whatever happens. */
    suspend fun readCustom(c: CustomSensor, info: AdapterInfo): IntArray? {
        val aim = c.module.isNotEmpty()
        if (aim && info.protocol !in "68") return null
        if (aim) command("ATSH${c.module}")
        try {
            val r = Parser.parse(command(c.request), info.protocol, c.request) as? Reply.Data ?: return null
            return r.messages.firstNotNullOfOrNull { c.payload(it.bytes) }
        } finally { if (aim) command("ATSH7DF") }
    }

    private var shortOk = true; private var shortFails = 0
    /** Asks for one brand-specific code. A trailing 1 saves waiting for further answers; adapters that trip over it are asked the long way. */
    private suspend fun probe(code: String, short: Boolean, info: AdapterInfo): Probe {
        suspend fun ask(c: String) = Parser.parse(command(c, 2500, 2500), info.protocol, c)
        var r = if (short && shortOk) ask(code + "1") else ask(code)
        val pending = r is Reply.Rejected && r.reason == 0x78
        if (short && shortOk && (r is Reply.Garbled || r is Reply.Rejected && r.reason == null || pending)) {
            r = ask(code); if (!pending && r !is Reply.Garbled && ++shortFails >= 3) shortOk = false }
        return when (r) {
            is Reply.Data -> r.messages.firstNotNullOfOrNull { m -> val want = listOf(code.take(2).toInt(16) + 0x40) + code.drop(2).chunked(2).map { it.toInt(16) }
                if (m.bytes.size > want.size && want.indices.all { m.bytes[it] == want[it] }) Probe.Answer(m.bytes.copyOfRange(want.size, m.bytes.size)) else null } ?: Probe.No
            is Reply.Rejected -> when (r.reason) { null -> Probe.Silent; 0x11, 0x7F -> Probe.Never; else -> Probe.No }
            is Reply.BusError, is Reply.Garbled, Reply.NoData -> Probe.Silent
        }
    }
    /** If this fails the adapter is reset, which also restores its address, so there is nothing to undo here. */
    suspend fun probe(module: String, codes: List<String>, info: AdapterInfo): List<Probe> {
        if (module.isNotEmpty()) command("ATSH$module")
        val out = codes.map { probe(it, module.isNotEmpty(), info) }
        if (module.isNotEmpty()) command("ATSH7DF")
        return out
    }
    suspend fun modules(info: AdapterInfo): List<String> {
        if (info.protocol !in "68") return listOf("")
        val known = info.ecus.keys.mapNotNull { it.toIntOrNull(16) }.filter { it in 0x7E8..0x7EF }.map { "%03X".format(it - 8) }.sorted()
        return known + (0x7E0..0x7E7).map { "%03X".format(it) }.filter { m -> m !in known && probe(m, listOf("220100", "2101"), info).any { it != Probe.Silent } }
    }

    suspend fun health(info: AdapterInfo): Health {
        val ready = (Parser.parse(command("0101"), info.protocol, "0101") as? Reply.Data)?.messages
            ?.sortedBy { it.ecu }?.firstNotNullOfOrNull { Parser.pids(it)[1]?.let(HealthParser::readiness) }
        if (!info.isCan) return Health(ready, emptyList(), "Only newer (CAN) vehicles report misfire counts", emptyMap())
        val mids = mutableSetOf<Int>(); var base = 0
        while (base <= 0xA0) { val cmd = "06%02X".format(base)
            val b = (Parser.parse(command(cmd), info.protocol, cmd) as? Reply.Data)?.messages?.sortedBy { it.ecu }?.firstOrNull { it.bytes.size >= 6 && it.bytes[1] == base }?.bytes ?: break
            mids += Parser.supported(base, b.copyOfRange(2, 6)); base += 0x20; if (base !in mids) break }
        suspend fun test(mid: Int): List<TestResult> { val cmd = "06%02X".format(mid)
            return (Parser.parse(command(cmd), info.protocol, cmd) as? Reply.Data)?.messages.orEmpty().flatMap { HealthParser.tests(it.bytes) }.filter { it.mid == mid } }
        val miss = HealthParser.misfires(mids.filter { it in 0xA2..0xAD }.flatMap { test(it) })
        val cat = listOf(0x21, 0x22).filter { it in mids }.associate { (it - 0x20) to test(it) }.filterValues { it.isNotEmpty() }
        return Health(ready, miss, if (miss.isEmpty()) "This vehicle does not report misfire counts" else null, cat)
    }

    /**
     * Erases stored codes, freeze frames and readiness. The one command here that changes anything, so it checks for
     * itself that the engine is off, and an unknown engine speed counts as running.
     */
    suspend fun clearCodes(info: AdapterInfo): String? {
        val rpm = read(listOf(0x0C), info).first[0x0C] ?: return "Could not confirm that the engine is off"
        if (rpm[0] * 256 + rpm[1] != 0) return "Turn the engine off and the ignition on, then try again"
        return when (val r = Parser.parse(send("04", 10_000), info.protocol, "04")) {
            is Reply.Data -> null; is Reply.Rejected -> "The vehicle refused"; Reply.NoData -> "The vehicle did not answer, so the codes may still be there"
            is Reply.BusError -> "The vehicle is not responding"; is Reply.Garbled -> "The answer was unreadable. Read the codes again to see what happened"
        }
    }
}
