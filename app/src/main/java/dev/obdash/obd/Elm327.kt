package dev.obdash.obd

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

class LinkLost(message: String, cause: Throwable? = null) : IOException(message, cause)
class NotAnElm(message: String) : IOException(message)

/**
 * The only commands this app can send. Everything here reads; clearing codes (04), actuator tests (08)
 * and anything that writes to a module are absent, and [Elm327.command] refuses them.
 */
object ReadOnly {
    private val at = Regex("AT(Z|E0|L0|S0|H1|AT1|CAF1|I|DPN|RV|SPA?[0-9A-C])")
    private val obd = Regex("01([0-9A-F]{2}){1,6}1?|02[0-9A-F]{4}|03|07|0A")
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

class Elm327(private val t: Transport) {
    private val buf = StringBuilder()
    var protocol: Char = '0'; private set
    var adapterId = ""; private set
    private var multiOk = true
    private var multiFails = 0
    private var suffixOk = true

    suspend fun command(cmd: String, timeoutMs: Long = 4000): String {
        require(ReadOnly.allows(cmd)) { "Blocked: $cmd is not a read command" }
        while (true) { val r = t.incoming.tryReceive(); if (r.isClosed) throw LinkLost("Link closed", r.exceptionOrNull()); if (r.isFailure) break }
        buf.clear()
        t.send(cmd + "\r")
        return try { readPrompt(timeoutMs) } catch (e: TimeoutCancellationException) {
            // Stop whatever it is doing and swallow the late answer, so it cannot be taken for the next one.
            t.send("\r")
            try { readPrompt(2500) } catch (e2: TimeoutCancellationException) { throw LinkLost("Adapter stopped answering", e2) }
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

    fun maxBatch(info: AdapterInfo) = if (info.isCan && multiOk) 6 else 1

    /** Reads PIDs. Missing ones are simply absent from the map. */
    suspend fun read(pids: List<Int>, info: AdapterInfo): Pair<Map<Int, IntArray>, Reply> {
        val oneEcu = info.ecus.size == 1
        // A trailing 1 tells the adapter to stop listening after one frame instead of waiting out its timer.
        val suffix = if (pids.size == 1 && oneEcu && suffixOk) "1" else ""
        val cmd = "01" + pids.joinToString("") { "%02X".format(it) } + suffix
        val reply = Parser.parse(command(cmd), info.protocol, cmd)
        val out = mutableMapOf<Int, IntArray>()
        if (reply is Reply.Data) for (m in reply.messages) for ((p, d) in Parser.pids(m))
            if (p in pids && info.ecuFor(p) == m.ecu) out[p] = d
        if (suffix.isNotEmpty() && (reply is Reply.Rejected || reply is Reply.Garbled)) suffixOk = false
        if (pids.size > 1) { if (out.size < pids.size) { if (++multiFails >= 2) multiOk = false } else multiFails = 0 }
        return out to reply
    }

    suspend fun scanCodes(info: AdapterInfo, now: Long): CodeScan {
        val codes = mutableListOf<Dtc>(); val un = linkedMapOf<DtcKind, String>()
        for (k in DtcKind.entries) when (val r = Parser.parse(command(k.mode, 8000), info.protocol, k.mode)) {
            is Reply.Data -> r.messages.forEach { codes += Dtcs.codes(it, k, info.isCan) }
            Reply.NoData -> un[k] = "no answer"
            is Reply.Rejected -> un[k] = "not supported by this vehicle"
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
}
