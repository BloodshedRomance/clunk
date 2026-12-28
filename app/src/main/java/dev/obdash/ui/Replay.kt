package dev.obdash.ui

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.obdash.Core
import dev.obdash.data.*
import dev.obdash.obd.Sensors
import dev.obdash.render.Frame
import dev.obdash.render.Renderer
import dev.obdash.render.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A saved session held in memory. Disconnects break the lines, and the cursor shows nothing where nothing was recorded. */
class SavedSource(private val series: Map<String, List<Pair<Long, Double>>>, private val drops: List<Long>) : Source {
    private fun index(l: List<Pair<Long, Double>>, t: Long): Int { val i = l.binarySearchBy(t) { it.first }; return if (i >= 0) i else -i - 2 } // last at or before t
    override fun window(key: String, from: Long, to: Long): List<Pair<Long, Double>> {
        val l = series[key] ?: return emptyList(); if (l.isEmpty()) return l
        val part = l.subList(index(l, from).coerceAtLeast(0), (index(l, to) + 2).coerceAtMost(l.size).coerceAtLeast(1).coerceAtLeast(index(l, from).coerceAtLeast(0)))
        val cuts = drops.filter { part.isNotEmpty() && it > part.first().first && it < part.last().first }
        return if (cuts.isEmpty()) part else (part + cuts.map { it to Double.NaN }).sortedBy { it.first }
    }
    override fun at(key: String, time: Long): Pair<Long, Double>? {
        val l = series[key] ?: return null; val p = l.getOrNull(index(l, time)) ?: return null
        val limit = Sensors.catalog()[key]?.let { Renderer.staleAfter(it) } ?: 3000
        return p.takeIf { time - it.first <= limit && drops.none { d -> d > p.first && d <= time } }
    }
}

private val groups = listOf(listOf("010C") to null, listOf("0104") to null, listOf("010D") to null, listOf("0105") to null, listOf("calc.trim1", "calc.trim2") to "Combined trims", listOf("0106", "0107") to "Bank 1 trims",
    listOf("0108", "0109") to "Bank 2 trims", listOf("0114.v") to null, listOf("0115.v") to null, listOf("0118.v") to null, listOf("0119.v") to null, listOf("013C", "013D") to "Catalyst")

/** Charts for whatever was recorded, related sensors together. */
fun replayCharts(have: Set<String>): List<Widget> {
    val used = groups.flatMap { it.first }.toSet(); var id = 0L
    return (groups.map { (k, t) -> k.filter { it in have } to t }.filter { it.first.isNotEmpty() } + have.filter { it !in used }.sorted().map { listOf(it) to null }).map { (k, t) ->
        val trim = k[0] in setOf("0106", "0107", "0108", "0109", "calc.trim1", "calc.trim2")
        Widget(id++, Kind.CHART, k, Presets.HIDDEN, Presets.HIDDEN, title = t.takeIf { k.size > 1 }, min = if (trim) -25.0 else null, max = if (trim) 25.0 else null) }
}

@Composable
fun ReplayScreen(core: Core, id: Long, graphs: () -> Unit, back: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val dens = LocalDensity.current; val r = remember(dens.density) { Renderer(dens.density) }
    var src by remember { mutableStateOf<SavedSource?>(null) }; var charts by remember { mutableStateOf<List<Widget>>(emptyList()) }; var len by remember { mutableLongStateOf(1) }; var session by remember { mutableStateOf<Session?>(null) }; var events by remember { mutableStateOf<List<EventRow>>(emptyList()) }
    LaunchedEffect(id) { withContext(Dispatchers.IO) {
        val s = core.dao.session(id) ?: return@withContext; val have = core.dao.sensors(id).map { it.sensor }.toSet(); val ev = core.dao.events(id)
        val m = have.associateWith { k -> core.dao.series(id, k).map { it.t to it.value } }
        len = maxOf(1000, m.values.maxOfOrNull { it.lastOrNull()?.first ?: 0 } ?: 0); charts = replayCharts(have); events = ev; session = s; src = SavedSource(m, ev.filter { it.kind == "disconnect" }.map { it.t }) } }
    var cursor by remember { mutableLongStateOf(0) }; var span by remember { mutableLongStateOf(60_000) }; var speed by remember { mutableIntStateOf(0) }; var exporting by remember { mutableStateOf(false) }
    LaunchedEffect(speed) { while (speed > 0) { delay(50); cursor = (cursor + 50L * speed).coerceAtMost(len); if (cursor >= len) speed = 0 } }
    fun export(ext: String) { exporting = true; scope.launch { try { val f = withContext(Dispatchers.IO) { val f = File(exports(c), Export.fileName(session!!, ext)); when (ext) { "csv" -> Export.csv(core.dao, id, f); "gpx" -> Export.gpx(core.dao, id, f); else -> Export.json(core.dao, id, f) }; f }; share(c, listOf(f), when (ext) { "csv" -> "text/csv"; "gpx" -> "application/gpx+xml"; else -> "application/json" }) } finally { exporting = false } } }
    Titled(if (session?.demo == true) "Replay · DEMO DATA" else "Replay", back, wide = true) {
        val s = src
        if (s == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return@Titled }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ if (speed == 0) { if (cursor >= len) cursor = 0; speed = 1 } else speed = 0 }) { Text(if (speed == 0) "Play" else "Pause") }
            TextButton({ speed = when (speed) { 1 -> 4; 4 -> 16; else -> 1 } }) { Text("${maxOf(1, speed)}×") }
            TextButton({ span = (span / 2).coerceAtLeast(5_000) }) { Text("Zoom in") }; TextButton({ span = (span * 2).coerceAtMost(maxOf(60_000, len)) }) { Text("Out") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) { TextButton(graphs) { Text("Graphs") }; TextButton({ export("csv") }, enabled = !exporting) { Text("CSV") }; TextButton({ export("json") }, enabled = !exporting) { Text("JSON") }
            if (charts.any { "gps.lat" in it.sensors }) TextButton({ export("gpx") }, enabled = !exporting) { Text("Track") }
            Text("%d:%02d of %d:%02d".format(cursor / 60000, cursor / 1000 % 60, len / 60000, len / 1000 % 60), color = Ink2, fontSize = 13.sp) }
        Slider(cursor.toFloat(), { cursor = it.toLong(); speed = 0 }, valueRange = 0f..len.toFloat())
        events.lastOrNull { it.t <= cursor && it.kind in setOf("connect", "disconnect") }?.takeIf { it.kind == "disconnect" }?.let { Text("Disconnected here: ${it.detail}", color = Warn, fontSize = 13.sp) }
        val end = if (len <= span) maxOf(len, span) else (cursor + span / 2).coerceIn(span, len)
        val drag = rememberDraggableState { px -> speed = 0; cursor = (cursor - (px * span / 1000f).toLong()).coerceIn(0, len) }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { items(charts, { it.id }) { w ->
            Canvas(Modifier.fillMaxWidth().height(150.dp).draggable(drag, Orientation.Horizontal).pointerInput(end, span) { detectTapGestures { p -> speed = 0; val left = 46.dp.toPx(); cursor = (end - span + ((p.x - left) / (size.width - left - 8.dp.toPx()) * span).toLong()).coerceIn(0, len) } }) {
                drawIntoCanvas { r.draw(it.nativeCanvas, RectF(0f, 0f, size.width, size.height), w, Frame(s, end, core.catalog(), true, null, cursor, span)) }
            }
        } }
    }
}
