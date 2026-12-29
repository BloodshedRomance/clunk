package dev.obdash.obd

import kotlin.concurrent.Volatile
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * A pretend ELM327 on a pretend 2007 Ram 4.7L. Used by the tests, and by demo mode, which is only ever
 * entered on purpose and is labelled on every screen. It answers in the adapter's real text format so the
 * whole path is exercised, not just the display.
 */
class SimAdapter(
    private val clock: () -> Long,
    private val latencyMs: Long = 25,
    val protocol: Char = '6',
    private val twoModules: Boolean = false,
    private val multi: Boolean = true,
    @Volatile var ignition: Boolean = true,
    @Volatile var linkUp: Boolean = true,
    private val identity: String = "ELM327 v1.5",
) : Transport {
    override val label = "Demo"
    override var incoming = Channel<String>(Channel.UNLIMITED)
    private val heard = ArrayList<String>(); private val lock = Lock()
    /** Every command received so far. */
    val sent: List<String> get() = lock.hold { heard.toList() }
    /** Test hook: return raw text to replace a reply, or null for the normal one. */
    @Volatile var override: ((String) -> String?)? = null
    private val t0 = clock()
    private var echo = true

    private val pids = listOf(0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x11, 0x13, 0x14, 0x15,
        0x18, 0x19, 0x1C, 0x1F, 0x20, 0x21, 0x2E, 0x2F, 0x31, 0x33, 0x3C, 0x3D, 0x40, 0x42, 0x44, 0x46)

    override suspend fun open() { if (!linkUp) throw IOException("Simulated adapter is off"); incoming = Channel(Channel.UNLIMITED); echo = true; frozen = false }
    override fun close() { incoming.close() }
    fun drop() { linkUp = false; incoming.close(LinkLost("Simulated link drop")) }

    override suspend fun send(text: String) {
        if (!linkUp) throw LinkLost("Simulated link drop")
        val cmd = text.trim(); lock.hold { heard += cmd }
        if (cmd.startsWith("01") && (cmd.length - 2) / 2 > freezesAbove) frozen = true
        if (frozen) return
        delay(latencyMs)
        val body = override?.invoke(cmd) ?: answer(cmd)
        if (linkUp) incoming.trySend((if (echo && cmd.isNotEmpty()) "$cmd\r" else "") + body + "\r\r>")
        if (cmd == "ATE0") echo = false
    }

    private fun answer(c: String): String = when {
        c.isEmpty() -> ""
        c == "ATZ" || c == "ATI" -> identity
        c == "ATDPN" -> "A$protocol"
        c == "ATRV" -> if (ignition) "14.1V" else "12.4V"
        c.startsWith("ATSH") -> { head = c.drop(4); "OK" }
        c.startsWith("AT") -> "OK"
        !ignition -> if (protocol in "6789") "SEARCHING...\rUNABLE TO CONNECT" else "BUS INIT: ...ERROR"
        c.startsWith("01") -> live(c)
        c == "03" && cleared -> frame("7E8", if (protocol in "6789") intArrayOf(0x43, 0) else intArrayOf(0x43, 0, 0, 0, 0, 0, 0))
        c == "03" -> frame("7E8", if (protocol in "6789") intArrayOf(0x43, 1, 0x04, 0x30) else intArrayOf(0x43, 0x04, 0x30, 0, 0, 0, 0))
        c == "07" && cleared -> frame("7E8", if (protocol in "6789") intArrayOf(0x47, 0) else intArrayOf(0x47, 0, 0, 0, 0, 0, 0))
        c == "07" -> frame("7E8", if (protocol in "6789") intArrayOf(0x47, 1, 0x03, 0x00) else intArrayOf(0x47, 0x03, 0x00, 0, 0, 0, 0))
        c == "0A" -> "NO DATA"
        c == "04" -> { cleared = true; frame("7E8", intArrayOf(0x44)) }
        c.startsWith("06") && protocol in "6789" -> monitor(c.substring(2, 4).toInt(16))
        (c.startsWith("22") || c.startsWith("21")) && c.length >= 4 -> hidden(c)
        c == "0902" -> vin()
        c.startsWith("02") -> freeze(c.substring(2, 4).toInt(16))
        else -> "?"
    }

    private var head = "7DF"
    /** Brand-specific codes this vehicle answers. One of them behaves like oil pressure, one is a long block with text in it. */
    private fun hidden(c: String): String {
        val code = if (c.length % 2 == 1) c.dropLast(1) else c; val mode = code.take(2).toInt(16)
        if (head != "7DF" && head != "7E0" && !(twoModules && head == "7E1")) return "NO DATA"
        val from = if (head == "7E1") "7E9" else "7E8"; val rpm = value(0x0C)?.let { (it[0] * 256 + it[1]) / 4 } ?: 0
        val d = if (head == "7E1") (if (code == "221940") intArrayOf(0x02, 0x58) else null) else when (code) { "221234" -> intArrayOf(0x01, 0x90); "22100A" -> intArrayOf(if (rpm == 0) 0 else (25 + rpm / 80).coerceAtMost(255)); "221017" -> intArrayOf(7); "221100" -> IntArray(17) { 'A'.code + it }; else -> null }
        return if (d != null) frame(from, intArrayOf(mode + 0x40) + code.drop(2).chunked(2).map { it.toInt(16) } + d) else frame(from, intArrayOf(0x7F, mode, if (mode == 0x21) 0x11 else 0x31))
    }

    private fun live(c: String): String {
        val body = c.drop(2).let { if (it.length % 2 == 1) it.dropLast(1) else it }
        val ask = body.chunked(2).map { it.toInt(16) }
        if (ask.size > 1 && !multi) return "NO DATA"
        val data = ask.mapNotNull { p -> value(p)?.let { intArrayOf(p) + it } }
        if (data.isEmpty()) return "NO DATA"
        var s = frame("7E8", data.fold(intArrayOf(0x41)) { a, b -> a + b })
        // A second module that also reports engine speed, slightly differently.
        if (twoModules && ask == listOf(0)) s += "\r" + frame("7E9", intArrayOf(0x41, 0, 0, 0x10, 0, 0))
        if (twoModules && 0x0C in ask) s = frame("7E9", intArrayOf(0x41, 0x0C, 0xFF, 0xFF)) + "\r" + s
        return s
    }

    /** Like some cheap adapters: hangs for good when asked for more than this many at once. */
    @Volatile var freezesAbove = 99; private var frozen = false
    @Volatile var cleared = false
    @Volatile var engineOff = false
    /** A made-up but well-formed VIN; empty for a vehicle that does not report one. */
    @Volatile var vin = "1M8GDM9AXKP042788"
    private fun vin(): String {
        if (vin.isEmpty()) return "NO DATA"
        val b = vin.map { it.code }
        if (protocol in "6789") return frame("7E8", intArrayOf(0x49, 2, 1) + b)
        return (listOf(0, 0, 0) + b).chunked(4).mapIndexed { i, x -> frame("", intArrayOf(0x49, 2, i + 1) + x) }.joinToString("\r")
    }
    private fun monitor(m: Int): String {
        val mids = listOf(0x20, 0x21, 0x22, 0x40, 0x60, 0x80, 0xA0, 0xA1) + (0xA2..0xA9)
        fun t(tid: Int, v: Int, max: Int) = intArrayOf(m, tid, 0x24, v shr 8, v and 255, 0, 0, max shr 8, max and 255)
        val d = when (m) { 0, 0x20, 0x40, 0x60, 0x80, 0xA0 -> intArrayOf(m) + bitmap(m, mids); 0x21 -> t(0x80, 300, 600); 0x22 -> t(0x80, 655, 600)
            in 0xA2..0xA9 -> t(0x0B, if (m == 0xA5) 6 else 0, 0xFFFF) + t(0x0C, if (m == 0xA5) 14 else 0, 0xFFFF); else -> return "NO DATA" }
        return frame("7E8", intArrayOf(0x46) + d)
    }

    private fun freeze(p: Int): String {
        if (cleared && p != 0) return "NO DATA"
        val d = when (p) {
            0x00 -> bitmap(0, listOf(2, 4, 5, 6, 7, 8, 9, 0x0C, 0x0D)); 0x02 -> intArrayOf(0x04, 0x30)
            0x04 -> intArrayOf(0x40); 0x05 -> intArrayOf(133); 0x06 -> intArrayOf(126); 0x07 -> intArrayOf(141); 0x08 -> intArrayOf(131); 0x09 -> intArrayOf(137)
            0x0C -> intArrayOf(0x22, 0x10); 0x0D -> intArrayOf(88); else -> return "NO DATA"
        }
        return frame("7E8", intArrayOf(0x42, p, 0) + d)
    }

    private fun bitmap(base: Int, have: List<Int>) = IntArray(4).also { b ->
        for (p in have) { val i = p - base - 1; if (i in 0..31) b[i / 8] = b[i / 8] or (0x80 shr (i % 8)) }
    }

    /** Readings this vehicle does not report. */
    @Volatile var lacks: Set<Int> = emptySet()
    fun value(p: Int): IntArray? {
        if (p !in pids && p != 0 || p in lacks) return null
        val t = (clock() - t0) / 1000.0
        val drive = (sin(2 * PI * t / 47) + 0.4 * sin(2 * PI * t / 13)).coerceAtLeast(0.0) / 1.4
        fun w(per: Double, amp: Double, ph: Double = 0.0) = amp * sin(2 * PI * t / per + ph)
        fun b(x: Double) = intArrayOf(x.toInt().coerceIn(0, 255))
        fun u(x: Double) = x.toInt().coerceIn(0, 65535).let { intArrayOf(it shr 8, it and 255) }
        fun tr(pct: Double) = b((pct + 100) * 1.28 + 0.5)
        return when (p) {
            0x00, 0x20, 0x40 -> bitmap(p, pids - lacks)
            0x01 -> if (cleared) intArrayOf(0, 0x07, 0x65, 0x65) else intArrayOf(0x81, 0x07, 0x65, 0x04); 0x03 -> intArrayOf(2, 2)
            0x04 -> b((22 + 60 * drive + w(1.7, 2.0)) * 2.55)
            0x05 -> b(40 + 94 - 60 * exp(-t / 90) + w(30.0, 1.0))
            0x06 -> tr(w(2.3, 3.5)); 0x07 -> tr(9 - 6 * drive); 0x08 -> tr(w(2.9, 3.0, 1.0)); 0x09 -> tr(5 - 4 * drive)
            0x0B -> b(35 + 55 * drive); 0x0C -> if (engineOff) u(0.0) else u((670 + 2600 * drive + w(0.9, 12.0)) * 4); 0x0D -> b(95 * drive)
            0x0E -> b((14 + 18 * drive + 64) * 2); 0x0F -> b(56.0); 0x11 -> b((15 + 45 * drive) * 2.55)
            0x13 -> intArrayOf(0x33)
            0x14 -> intArrayOf(((0.45 + w(1.3, 0.38)) * 200).toInt(), 0x80)
            0x15 -> intArrayOf(((0.66 + w(17.0, 0.05)) * 200).toInt(), 0xFF)
            0x18 -> intArrayOf(((0.45 + w(1.5, 0.36, 2.0)) * 200).toInt(), 0x80)
            0x19 -> intArrayOf(((0.40 + w(1.9, 0.27, 1.0)) * 200).toInt(), 0xFF)
            0x1C -> intArrayOf(3); 0x1F -> u(t); 0x21 -> u(12.0); 0x2E -> b(60 * drive); 0x2F -> b(150.0); 0x31 -> u(400.0); 0x33 -> b(99.0)
            0x3C -> u((480 + 380 * drive + 40) * 10); 0x3D -> u((470 + 390 * drive + 40) * 10); 0x42 -> u(14100 + w(5.0, 60.0)); 0x44 -> u((1 - 0.12 * drive) * 32768); 0x46 -> b(47.0)
            else -> null
        }
    }

    /** Formats a message the way ELM327 prints it with headers on and spaces off. */
    fun frame(ecu: String, d: IntArray): String {
        fun h(x: IntArray) = x.joinToString("") { hex(it) }
        if (protocol !in "6789") {
            val b = intArrayOf(0x48, 0x6B, 0x10) + d
            return h(b + if (protocol in "12") Parser.crcJ1850(b, b.size) else b.sum() and 255)
        }
        val head = if (protocol in "68") ecu else "18DAF1" + if (ecu == "7E8") "10" else "18"
        if (d.size <= 7) return head + h(intArrayOf(d.size) + d)
        val out = mutableListOf(head + h(intArrayOf(0x10 or (d.size shr 8), d.size and 255) + d.copyOf(6)))
        d.drop(6).chunked(7).forEachIndexed { i, c -> out += head + h(intArrayOf(0x20 or ((i + 1) and 15)) + c.toIntArray() + IntArray(7 - c.size)) }
        return out.joinToString("\r")
    }
}
