package dev.obdash.obd

/** What the adapter said, with the "no answer" cases kept apart because each needs different handling. */
sealed interface Reply {
    data class Data(val messages: List<EcuMessage>) : Reply
    data object NoData : Reply
    /** The adapter does not know the command, or the vehicle refused it. */
    data class Rejected(val text: String, /** The vehicle's own reason code. */ val reason: Int? = null) : Reply
    /** The adapter works but the vehicle bus does not (ignition off, wrong protocol, wiring). */
    data class BusError(val text: String) : Reply
    /** Damaged or cut-off text. Never turned into a value. */
    data class Garbled(val text: String) : Reply
}

data class EcuMessage(val ecu: String, val bytes: IntArray) {
    override fun equals(other: Any?) = other is EcuMessage && ecu == other.ecu && bytes.contentEquals(other.bytes)
    override fun hashCode() = ecu.hashCode() * 31 + bytes.contentHashCode()
}

object Parser {
    /** A well-formed answer, but to something else: a late one, or a cheap adapter repeating its last one because the vehicle said nothing. */
    const val OTHER = "answer to another request"
    private val busErrors = listOf("UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS BUSY", "FB ERROR", "BUS INIT: ERROR",
        "BUS INIT: ...ERROR", "LV RESET", "ACT ALERT", "LP ALERT")
    private val garbled = listOf("DATA ERROR", "BUFFER FULL", "<RX ERROR", "RX ERROR", "STOPPED", "ERR")

    fun lines(raw: String): List<String> = raw.replace(">", "").replace("\u0000", "").split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** [protocol] is the ELM protocol number (1-9, A-C). Expects headers on (ATH1) and spaces off (ATS0). */
    fun parse(raw: String, protocol: Char, request: String): Reply {
        val ls = lines(raw).filterNot { it.equals(request, true) }.mapNotNull { l ->
            var x = l.uppercase()
            if (x.startsWith("SEARCHING...")) x = x.removePrefix("SEARCHING...").trim()
            if (x.startsWith("BUS INIT:") && "ERROR" !in x) x = x.substringAfter("OK", "").trim()
            x.ifEmpty { null }
        }
        if (ls.isEmpty()) return Reply.Garbled("empty reply")
        val all = ls.joinToString(" ")
        busErrors.firstOrNull { it in all }?.let { return Reply.BusError(it) }
        if (ls.any { it == "NO DATA" || it == "NODATA" }) return Reply.NoData
        if (ls.any { it == "?" }) return Reply.Rejected("?")
        garbled.firstOrNull { it in all }?.let { return Reply.Garbled(it) }
        val frames = ls.map { hexBytes(it.replace(" ", ""), protocol) ?: return Reply.Garbled(it.take(40)) }
        val msgs = if (protocol in "6789ABC") can(frames) else legacy(frames)
        msgs ?: return Reply.Garbled(all.take(60))
        val mode = request.take(2).toIntOrNull(16) ?: return Reply.Data(msgs)
        val good = msgs.filter { it.bytes.isNotEmpty() && it.bytes[0] == mode + 0x40 }
        if (good.isNotEmpty()) return Reply.Data(good)
        msgs.lastOrNull { it.bytes.size >= 2 && it.bytes[0] == 0x7F }?.let { return Reply.Rejected("refused by vehicle", it.bytes.getOrNull(2)) }
        return Reply.Garbled(OTHER)
    }

    private class Frame(val ecu: String, val data: IntArray)

    private fun hexBytes(s: String, protocol: Char): Frame? {
        if (s.any { it !in "0123456789ABCDEF" }) return null
        return when (protocol) {
            '6', '8', 'B', 'C' -> if (s.length < 5 || s.length % 2 == 0) null else Frame(s.take(3), bytes(s.drop(3)))
            '7', '9', 'A' -> if (s.length < 10 || s.length % 2 != 0) null else Frame(s.substring(6, 8), bytes(s.drop(8)))
            else -> { // 3 header bytes, data, checksum
                if (s.length < 10 || s.length % 2 != 0) return null
                val b = bytes(s)
                if (protocol in "345" && b.dropLast(1).sum() and 0xFF != b.last()) return null
                if (protocol in "12" && crcJ1850(b, b.size - 1) != b.last()) return null
                Frame(s.substring(4, 6), b.copyOfRange(3, b.size - 1))
            }
        }
    }

    fun crcJ1850(b: IntArray, n: Int): Int {
        var c = 0xFF
        for (i in 0 until n) { c = c xor b[i]; repeat(8) { c = if (c and 0x80 != 0) ((c shl 1) xor 0x1D) and 0xFF else (c shl 1) and 0xFF } }
        return c xor 0xFF
    }

    private fun bytes(s: String) = IntArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16) }

    /** ISO 15765-2 reassembly. A missing or out-of-order frame drops the whole message. */
    private fun can(frames: List<Frame>): List<EcuMessage>? {
        val out = mutableListOf<EcuMessage>()
        for ((ecu, fs) in frames.groupBy { it.ecu }) {
            var buf: MutableList<Int>? = null; var need = 0; var seq = 0
            for (f in fs) {
                val d = f.data; if (d.isEmpty()) return null
                when (d[0] shr 4) {
                    0 -> { val n = d[0] and 15; if (n == 0 || d.size < n + 1) return null; out += EcuMessage(ecu, d.copyOfRange(1, n + 1)) }
                    1 -> { if (d.size < 8) return null; need = (d[0] and 15) * 256 + d[1]; buf = d.drop(2).toMutableList(); seq = 1 }
                    2 -> {
                        val b = buf ?: return null
                        if (d[0] and 15 != seq) return null
                        seq = (seq + 1) and 15; b += d.drop(1)
                        if (b.size >= need) { out += EcuMessage(ecu, b.take(need).toIntArray()); buf = null }
                    }
                    3 -> Unit
                    else -> return null
                }
            }
            if (buf != null) return null
        }
        return out
    }

    private fun legacy(frames: List<Frame>) = frames.map { EcuMessage(it.ecu, it.data) }

    /** Splits a mode 01 reply into PID -> data bytes. Stops at anything it cannot size, rather than guessing. */
    fun pids(m: EcuMessage): Map<Int, IntArray> {
        val out = linkedMapOf<Int, IntArray>(); var i = 1; val b = m.bytes
        while (i < b.size) {
            val n = Sensors.lengths[b[i]] ?: break
            if (i + 1 + n > b.size) break
            out[b[i]] = b.copyOfRange(i + 1, i + 1 + n); i += 1 + n
        }
        return out
    }

    /** Supported-PID bitmap for the 32 PIDs after [base]. */
    fun supported(base: Int, d: IntArray): Set<Int> =
        (0 until 32).filter { d[it / 8] shr (7 - it % 8) and 1 == 1 }.map { base + 1 + it }.toSet()
}
