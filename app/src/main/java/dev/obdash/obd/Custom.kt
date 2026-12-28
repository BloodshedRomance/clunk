package dev.obdash.obd

import kotlinx.serialization.Serializable

/** A vehicle-specific sensor, typed in or imported from a Torque PID list. Only read requests are accepted. */
@Serializable
data class CustomSensor(
    val id: Long, val name: String, val short: String, val request: String, val formula: String,
    val unit: String = "", val min: Double = 0.0, val max: Double = 100.0,
    /** CAN address of one module (7E0 to 7E7), or blank to ask everyone. */
    val module: String = "",
    /** Read only now and then unless it is on screen, so many of these can be logged without slowing the rest. */
    val slow: Boolean = false,
) {
    val key get() = "custom.$id"

    /** Null when usable, otherwise what is wrong with it. */
    fun problem(): String? = when {
        name.isBlank() -> "Give it a name"
        !request.matches(Regex("01[0-9A-F]{2}|21[0-9A-F]{2}|22[0-9A-F]{4}")) -> "The request must be a read: 01xx, 21xx or 22xxxx"
        module.isNotEmpty() && !module.matches(Regex("7E[0-7]")) -> "The module must be 7E0 to 7E7, or blank"
        min >= max -> "The low end of the range must be below the high end"
        else -> runCatching { Formula(formula) }.exceptionOrNull()?.message
    }

    fun sensor(): Sensor { val f = Formula(formula)
        return Sensor(key, null, name, short.ifBlank { name }.take(16), unit, min, max, if (max - min < 20) 2 else 0, if (slow) Pace.RARE else Pace.MEDIUM, custom = this) { d -> f.eval(d)?.takeIf { it.isFinite() } } }

    /** Bytes after the echoed request, or null if this message answers something else. */
    fun payload(b: IntArray): IntArray? {
        val want = request.chunked(2).map { it.toInt(16) }.let { listOf(it[0] + 0x40) + it.drop(1) }
        return if (b.size > want.size && want.indices.all { b[it] == want[it] }) b.copyOfRange(want.size, b.size) else null
    }

    companion object {
        /**
         * Torque's CSV: Name, ShortName, ModeAndPID, Equation, Min, Max, Units, Header.
         * Returns the usable rows and a reason for each one skipped, so nothing disappears quietly.
         */
        fun importTorque(text: String, firstId: Long): Pair<List<CustomSensor>, List<String>> {
            val ok = mutableListOf<CustomSensor>(); val bad = mutableListOf<String>()
            for (line in text.lines().filter { it.isNotBlank() }) {
                val c = csv(line).map { it.trim() }
                if (c.size < 4 || c[0].equals("name", true)) { if (c.size in 2..3) bad += "${c[0]}: incomplete row"; continue }
                fun n(i: Int, d: Double) = c.getOrNull(i)?.toDoubleOrNull() ?: d
                val lo = n(4, 0.0); val hi = n(5, 100.0)
                val s = CustomSensor(firstId + ok.size, c[0].take(60), c[1].take(16), c[2].removePrefix("0x").uppercase(), c[3], c.getOrElse(6) { "" }, lo, if (hi > lo) hi else lo + 100,
                    c.getOrElse(7) { "" }.uppercase().let { if (it == "AUTO" || it == "7DF") "" else it })
                s.problem()?.let { bad += "${c[0]}: $it" } ?: ok.add(s)
            }
            return ok to bad
        }
        /** The same format, for sharing. Opens in this app and in Torque. */
        fun exportTorque(l: List<CustomSensor>): String { fun q(s: String) = "\"" + s.replace("\"", "\"\"").replace('\n', ' ') + "\""
            return "Name,ShortName,ModeAndPID,Equation,Min Value,Max Value,Units,Header\n" + l.joinToString("") { listOf(q(it.name), q(it.short), it.request, q(it.formula), it.min.toString(), it.max.toString(), q(it.unit), it.module).joinToString(",") + "\n" } }
        private fun csv(l: String): List<String> { val out = mutableListOf<String>(); val b = StringBuilder(); var q = false; var i = 0
            while (i < l.length) { val ch = l[i]; when { q && ch == '"' && l.getOrNull(i + 1) == '"' -> { b.append('"'); i++ }; ch == '"' -> q = !q; ch == ',' && !q -> { out += b.toString(); b.clear() }; else -> b.append(ch) }; i++ }
            out += b.toString(); return out }
    }
}

/** Arithmetic on reply bytes A, B, C and so on: + - * / ( ) and SIGNED(A). Missing bytes give no value. */
class Formula(text: String) {
    private sealed interface N
    private class Num(val v: Double) : N
    private class Var(val i: Int) : N
    private class Op(val c: Char, val a: N, val b: N) : N
    private class Signed(val a: N) : N
    private val s = text.uppercase().filterNot { it.isWhitespace() }; private var p = 0; private val root: N

    init { if (s.isEmpty()) error("The formula is empty"); root = sum(); if (p != s.length) error("Formula not understood at \"${s.drop(p).take(8)}\"") }

    private fun error(m: String): Nothing = throw IllegalArgumentException(m)
    private fun sum(): N { var a = term(); while (p < s.length && s[p] in "+-") { val c = s[p++]; a = Op(c, a, term()) }; return a }
    private fun term(): N { var a = unit(); while (p < s.length && s[p] in "*/") { val c = s[p++]; a = Op(c, a, unit()) }; return a }
    private fun unit(): N {
        if (p >= s.length) error("The formula ends too early")
        if (s[p] == '-') { p++; return Op('-', Num(0.0), unit()) }
        if (s[p] == '(') { p++; val a = sum(); if (s.getOrNull(p) != ')') error("A bracket is not closed"); p++; return a }
        if (s.startsWith("SIGNED(", p)) { p += 6; return Signed(unit()) }
        if (s[p].isDigit() || s[p] == '.') { val b = p; while (p < s.length && (s[p].isDigit() || s[p] == '.')) p++; return Num(s.substring(b, p).toDoubleOrNull() ?: error("Bad number")) }
        if (s[p] in 'A'..'Z' && s.getOrNull(p + 1)?.isLetter() != true) return Var(s[p++] - 'A')
        error("Formula not understood at \"${s.drop(p).take(8)}\"")
    }
    fun eval(d: IntArray): Double? = go(root, d)
    private fun go(n: N, d: IntArray): Double? = when (n) {
        is Num -> n.v; is Var -> d.getOrNull(n.i)?.toDouble(); is Signed -> go(n.a, d)?.let { if (it > 127) it - 256 else it }
        is Op -> { val a = go(n.a, d); val b = go(n.b, d); if (a == null || b == null) null else when (n.c) { '+' -> a + b; '-' -> a - b; '*' -> a * b; else -> if (b == 0.0) null else a / b } }
    }
}
