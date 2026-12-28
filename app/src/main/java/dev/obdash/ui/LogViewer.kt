package dev.obdash.ui

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.obdash.Core
import dev.obdash.data.SessionInfo
import dev.obdash.obd.Sensors
import dev.obdash.obd.Units
import dev.obdash.render.LogData
import dev.obdash.render.LogPlot
import dev.obdash.render.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun loadLog(core: Core, id: Long): LogData? = withContext(Dispatchers.IO) {
    val s = core.dao.session(id) ?: return@withContext null; val drops = core.dao.events(id).filter { it.kind == "disconnect" }.map { it.t }.sorted().toLongArray(); val cat = Sensors.catalog(false)
    // Where the vehicle was belongs on a map, not on a graph.
    val tracks = core.dao.sensors(id).filter { it.sensor != "gps.lat" && it.sensor != "gps.lon" }.mapNotNull { k -> val sensor = cat[k.sensor] ?: return@mapNotNull null
        val r = core.dao.series(id, k.sensor); Units.values(sensor, r.map { it.t to it.value }).let { v -> if (v.isEmpty()) null else Track(Units.view(sensor), LongArray(v.size) { v[it].first }, DoubleArray(v.size) { v[it].second }, drops) } }
    val order = cat.keys.withIndex().associate { it.value to it.index }
    LogData(s, tracks.sortedBy { order[it.sensor.key] }, maxOf(1000, tracks.maxOfOrNull { it.last } ?: 0))
}

/** The stretch of a recording on screen. Never shorter than two seconds and never past either end. */
data class Stretch(val from: Long, val to: Long) {
    val span get() = to - from
    /** [at] is the moment that stays under the fingers, [by] over 1 zooms in, [move] is added in milliseconds. */
    fun change(at: Long, by: Float, move: Long, length: Long): Stretch {
        val s = (span / by.coerceIn(0.1f, 10f)).toLong().coerceIn(minOf(2000L, length), length); val f = (at - (at - from).toDouble() / span * s).toLong() + move
        return f.coerceIn(0, length - s).let { Stretch(it, it + s) } }
}

/** Every sensor of a recording on one timeline, switched on and off with a checkbox. [asked] 0 opens the newest recording. */
@Composable
fun LogViewerScreen(core: Core, asked: Long, report: (Long) -> Unit, back: () -> Unit) {
    val all by core.dao.sessions().collectAsStateWithLifecycle(null); val rec by core.recorder.current.collectAsStateWithLifecycle()
    var picked by rememberSaveable { mutableLongStateOf(asked) }; val list = all?.filter { it.samples > 0 }; LaunchedEffect(list == null) { if (picked == 0L) list?.firstOrNull()?.let { picked = it.id } }
    // Recording, stretch and cursor, so turning the phone keeps the place.
    var place by rememberSaveable { mutableStateOf(longArrayOf()) }
    var again by remember { mutableIntStateOf(0) }; var data by remember { mutableStateOf<LogData?>(null) }; var loading by remember { mutableStateOf(true) }
    LaunchedEffect(picked, again) { if (picked != 0L) { loading = true; data = loadLog(core, picked); loading = false } }
    val land = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE; val title = if (data?.session?.demo == true) "Graphs · DEMO DATA" else "Graphs"
    // Sideways there is no height to spare, so everything above the graph shares one row.
    @Composable fun frame(c: @Composable ColumnScope.() -> Unit) { if (land) Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), content = c) else Titled(title, back, true, c) }
    frame {
        val d = data
        if (list?.isEmpty() == true) { Text("Nothing recorded yet. Tap Record on a dashboard to start.", color = Ink2); return@frame }
        Row(verticalAlignment = Alignment.CenterVertically) { if (land) { TextButton(back) { Text("Back") }; Text(title, color = Ink) }; RecordingPick(list.orEmpty(), picked) { picked = it }
            Spacer(Modifier.weight(1f)); if (rec?.id == picked) TextButton({ again++ }) { Text("Update") }; if (d != null) TextButton({ report(picked) }) { Text("Report, PDF") } }
        if (d == null || loading) { if (loading) LinearProgressIndicator(Modifier.fillMaxWidth()) else Text("That recording is gone.", color = Ink2); return@frame }
        if (d.tracks.isEmpty()) { Text("This recording has no readings.", color = Ink2); return@frame }
        key(d) { Viewer(core, d, place.takeIf { it.size == 4 && it[0] == d.session.id && it[2] <= d.length }) { v, c -> place = longArrayOf(d.session.id, v.from, v.to, c) } }
    }
}

@Composable private fun RecordingPick(l: List<SessionInfo>, now: Long, set: (Long) -> Unit) { var open by remember { mutableStateOf(false) }; fun name(s: SessionInfo) = date(s.startedAt) + if (s.demo) " · DEMO" else ""
    Box { TextButton({ open = true }) { Text((l.firstOrNull { it.id == now }?.let(::name) ?: "Recordings") + " ▾") }
        DropdownMenu(open, { open = false }) { l.take(30).forEach { s -> DropdownMenuItem({ Column { Text(name(s)); Text(listOfNotNull(LogData.clock(s.lastT ?: 0) + " long", s.vehicle.ifEmpty { null }).joinToString(" · "), color = Ink2, fontSize = 12.sp) } }, { open = false; set(s.id) }) } } } }

@Composable
private fun ColumnScope.Viewer(core: Core, d: LogData, place: LongArray?, moved: (Stretch, Long) -> Unit) {
    val dens = LocalDensity.current.density; val plot = remember(dens) { LogPlot(dens) }; val land = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Each sensor keeps its color for as long as it is checked, whatever else comes and goes.
    var lines by remember { mutableStateOf(core.settings.graphed.filter { d.track(it) != null }.take(LogPlot.MAX_LINES).mapIndexed { i, k -> k to i }.ifEmpty { listOf(d.tracks[0].sensor.key to 0) }) }
    var focus by remember { mutableStateOf(lines.firstOrNull()?.first) }; var view by remember { mutableStateOf(place?.let { Stretch(it[1], it[2]) } ?: Stretch(0, d.length)) }; var cursor by remember { mutableLongStateOf(place?.get(3) ?: (d.length / 2)) }; LaunchedEffect(view, cursor) { moved(view, cursor) }; var full by remember { mutableStateOf(false) }
    fun show(l: List<Pair<String, Int>>) { lines = l; full = false; if (l.none { it.first == focus }) focus = l.lastOrNull()?.first
        core.settings.graphed = core.settings.graphed.filter { d.track(it) == null } + l.map { it.first } }
    fun toggle(k: String) { if (lines.any { it.first == k }) show(lines.filter { it.first != k }) else {
        val slot = (0 until LogPlot.MAX_LINES).firstOrNull { s -> lines.none { it.second == s } }; if (slot == null) full = true else { show(lines + (k to slot)); focus = k } } }

    val graph: @Composable (Modifier) -> Unit = { m ->
        Canvas(m.clip(RoundedCornerShape(10.dp)).semantics { contentDescription = "Graph of the checked sensors" }.pointerInput(d) {
            val a = plot.area(size.width.toFloat(), size.height.toFloat())
            awaitEachGesture {
                val down = awaitFirstDown(); var two = false; cursor = plot.timeAt(down.position.x, a, view.from, view.to).coerceIn(view.from, view.to)
                while (true) {
                    val e = awaitPointerEvent(); val on = e.changes.filter { it.pressed }; if (on.isEmpty()) break
                    if (on.size >= 2) { two = true; val mid = e.calculateCentroid(useCurrent = false); if (mid.x.isFinite()) view = view.change(plot.timeAt(mid.x, a, view.from, view.to), e.calculateZoom(), -(e.calculatePan().x / a.width() * view.span).toLong(), d.length) }
                    // After a pinch, the finger that lifts last must not throw the cursor across the graph.
                    else if (!two) cursor = plot.timeAt(on[0].position.x, a, view.from, view.to).coerceIn(view.from, view.to)
                    e.changes.forEach { it.consume() }
                }
            }
        }) { val s = view; val at = cursor; val l = lines; val f = focus; drawIntoCanvas { plot.draw(it.nativeCanvas, size.width, size.height, d, l, f, s.from, s.to, at) } }
    }
    // What the lines read at the cursor, together, wherever the list is scrolled to.
    // Each has a fixed place, so nothing moves when a number gets longer.
    val reading: @Composable (Pair<String, Int>, Modifier) -> Unit = { (k, slot), m -> d.track(k)?.let { t ->
            Row(m.clip(RoundedCornerShape(6.dp)).background(if (k == focus) Tile else Color.Transparent).clickable { focus = k }.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp, 4.dp).background(Color(LogPlot.color(slot)), RoundedCornerShape(2.dp))); Text(" ${t.sensor.short} ", color = Ink2, fontSize = 13.sp)
                Text(t.at(cursor)?.let { "${Units.format(it, t.sensor.decimals)} ${t.sensor.unit}" } ?: "—", color = Ink, fontSize = 13.sp, maxLines = 1) } } }
    val controls: @Composable () -> Unit = {
        if (!land) BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 6.dp)) { val across = (maxWidth / 180.dp).toInt().coerceIn(2, 4)
            Column { lines.chunked(across).forEach { l -> Row { l.forEach { reading(it, Modifier.weight(1f)) }; repeat(across - l.size) { Spacer(Modifier.weight(1f)) } } } } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("At " + LogData.clock(cursor), color = Ink, modifier = if (land) Modifier.padding(end = 8.dp) else Modifier.weight(1f))
            if (land) Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) { lines.forEach { reading(it, Modifier.width(150.dp)) } }
            fun zoom(by: Float) { view = view.change(if (cursor in view.from..view.to) cursor else (view.from + view.to) / 2, by, 0, d.length) }
            TextButton({ zoom(0.5f) }, enabled = view.span < d.length) { Text("−", fontSize = 20.sp, modifier = Modifier.semantics { contentDescription = "Zoom out" }) }
            TextButton({ zoom(2f) }, enabled = view.span > 2000) { Text("+", fontSize = 20.sp, modifier = Modifier.semantics { contentDescription = "Zoom in" }) }
            TextButton({ view = Stretch(0, d.length) }, enabled = view.span < d.length) { Text("Whole trip") }
        }
        if (full || !land) Text(if (full) "Eight lines is the most that stays readable. Uncheck one first." else "Drag to read values. Pinch to zoom, two fingers to move.", color = if (full) Warn else Ink2, fontSize = 12.sp)
    }
    val sensors: @Composable (Modifier) -> Unit = { m ->
        LazyColumn(m) {
            items(d.tracks, { it.sensor.key }) { t -> val k = t.sensor.key; val s = t.sensor; val slot = lines.firstOrNull { it.first == k }?.second
                val r = remember(view) { t.range(view.from, view.to) }; fun n(v: Double) = Units.format(v, s.decimals)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (k == focus && slot != null) Tile else Color.Transparent).clickable { if (slot == null) toggle(k) else focus = k }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(slot != null, { toggle(k) }, Modifier.semantics { contentDescription = "Show ${s.name}" }); Box(Modifier.size(14.dp, 4.dp).background(if (slot != null) Color(LogPlot.color(slot)) else Color.Transparent, RoundedCornerShape(2.dp)))
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) { Text(s.name, color = if (slot != null) Ink else Ink2, fontSize = 14.sp); Text(r?.let { "${n(it.first)} to ${n(it.second)}" } ?: "nothing here", color = Ink2, fontSize = 12.sp) }
                    Text(t.at(cursor)?.let { "${n(it)} ${s.unit}" } ?: "—", color = if (slot != null) Ink else Ink2, modifier = Modifier.padding(end = 8.dp))
                }
            }
            item { TextButton({ show(emptyList()) }, enabled = lines.isNotEmpty()) { Text("Uncheck all") } }
        }
    }
    if (land) Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Column(Modifier.weight(1f)) { graph(Modifier.fillMaxWidth().weight(1f)); controls() }; sensors(Modifier.width(290.dp).fillMaxHeight()) }
    else { graph(Modifier.fillMaxWidth().weight(0.45f)); controls(); sensors(Modifier.fillMaxWidth().weight(0.55f)) }
}
