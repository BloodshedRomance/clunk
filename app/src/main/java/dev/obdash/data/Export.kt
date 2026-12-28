package dev.obdash.data

import dev.obdash.obd.CodeScan
import dev.obdash.obd.Sensors
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Writes a session as it was recorded: one row per reading, each with its own time, and no invented rows. */
object Export {
    private fun names(k: String) = Sensors.catalog()[k]?.name ?: k
    private fun csv(s: String) = if (s.any { it in ",\"\n\r" }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    private fun q(s: String) = JsonPrimitive(s).toString()
    private const val PAGE = 5000

    fun fileName(s: Session, ext: String) = (if (s.demo) "DEMO-" else "") + "obd-" +
        DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(s.startedAt)) + "." + ext

    private suspend fun rows(dao: ObdDao, id: Long, each: (SampleRow) -> Unit) { var o = 0; while (true) { val p = dao.page(id, PAGE, o); p.forEach(each); if (p.size < PAGE) return; o += PAGE } }

    suspend fun csv(dao: ObdDao, id: Long, out: File) {
        val s = dao.session(id)!!; val ev = ArrayDeque(dao.events(id))
        out.bufferedWriter().use { w ->
            w.write("time_utc,elapsed_s,type,pid,name,value,unit,note\n")
            fun line(t: Long, type: String, pid: String, name: String, v: String, u: String, note: String) =
                w.write(listOf(Instant.ofEpochMilli(s.startedAt + t).toString(), "%.3f".format(java.util.Locale.US, t / 1000.0), type, pid, name, v, u, note).joinToString(",") { csv(it) } + "\n")
            fun drain(t: Long) { while (ev.isNotEmpty() && ev.first().t <= t) ev.removeFirst().let { line(it.t, it.kind, "", "", "", "", (if (s.demo) "DEMO DATA. " else "") + it.detail) } }
            rows(dao, id) { r -> drain(r.t); line(r.t, "sample", r.sensor, names(r.sensor), r.value.toString(), r.unit, "") }
            drain(Long.MAX_VALUE)
        }
    }

    suspend fun json(dao: ObdDao, id: Long, out: File) {
        val s = dao.session(id)!!
        out.bufferedWriter().use { w ->
            w.write("{\"format\":\"obd-dash-1\",\"demo\":${s.demo},\"started_utc\":${q(Instant.ofEpochMilli(s.startedAt).toString())},\"ended_utc\":${s.endedAt?.let { q(Instant.ofEpochMilli(it).toString()) }},")
            w.write("\"adapter\":${q(s.adapter)},\"protocol\":${q(s.protocol)},\n\"sensors\":{")
            w.write(dao.sensors(id).joinToString(",") { "${q(it.sensor)}:{\"name\":${q(names(it.sensor))},\"unit\":${q(it.unit)},\"count\":${it.n}}" })
            w.write("},\n\"events\":["); w.write(dao.events(id).joinToString(",") { "{\"t_ms\":${it.t},\"kind\":${q(it.kind)},\"detail\":${q(it.detail)}}" })
            w.write("],\n\"samples\":["); var first = true
            rows(dao, id) { r -> if (!first) w.write(","); first = false; w.write("\n{\"t_ms\":${r.t},\"pid\":${q(r.sensor)},\"value\":${r.value},\"unit\":${q(r.unit)}}") }
            w.write("]}\n")
        }
    }

    /** Plain-text code report, for saving and sharing. Says "not answered" where that is the truth. */
    fun report(c: CodeScan, demo: Boolean, rec: String?): String = buildString {
        if (demo) appendLine("DEMO DATA, not from a vehicle")
        appendLine("Code scan " + DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(c.takenAt)))
        rec?.let { appendLine(it) }
        for (k in dev.obdash.obd.DtcKind.entries) {
            appendLine(); appendLine(k.label + " codes")
            val l = c.codes.filter { it.kind == k }
            c.unanswered[k]?.let { appendLine("  Unknown: $it") } ?: if (l.isEmpty()) appendLine("  None") else l.forEach { appendLine("  ${it.code}  ${it.text} (module ${it.ecu})") }
        }
        appendLine(); appendLine("Freeze frame")
        if (c.freezeFrames.isEmpty()) appendLine("  " + (c.freezeProblem?.let { "Unknown: $it" } ?: "None stored"))
        for (f in c.freezeFrames) { appendLine("  Saved with ${f.code} (module ${f.ecu})"); f.values.forEach { (s, v) -> appendLine("    ${s.name}: ${dev.obdash.obd.Units.format(v, s.decimals)} ${s.unit}") } }
    }
}
