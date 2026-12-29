package dev.obdash.ui

import android.content.res.Configuration
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.obdash.Core
import dev.obdash.data.*
import dev.obdash.obd.Sensors
import dev.obdash.render.Colors
import dev.obdash.render.Frame
import dev.obdash.render.LogData
import dev.obdash.render.Renderer
import dev.obdash.render.draw
import dev.obdash.render.ReportData
import dev.obdash.render.Source
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A saved session held in memory. Disconnects break the lines, and the cursor shows nothing where nothing was recorded. A reading can still be asked for up to [hold] ms later, but never across a disconnect. */
class SavedSource(private val series: Map<String, List<Pair<Long, Double>>>, private val drops: List<Long>, private val hold: Long = 0) : Source {
    private fun index(l: List<Pair<Long, Double>>, t: Long): Int { val i = l.binarySearchBy(t) { it.first }; return if (i >= 0) i else -i - 2 } // last at or before t
    override fun window(key: String, from: Long, to: Long): List<Pair<Long, Double>> {
        val l = series[key] ?: return emptyList(); if (l.isEmpty()) return l
        val part = l.subList(index(l, from).coerceAtLeast(0), (index(l, to) + 2).coerceAtMost(l.size).coerceAtLeast(1).coerceAtLeast(index(l, from).coerceAtLeast(0)))
        val cuts = drops.filter { part.isNotEmpty() && it > part.first().first && it < part.last().first }
        return if (cuts.isEmpty()) part else (part + cuts.map { it to Double.NaN }).sortedBy { it.first }
    }
    override fun at(key: String, time: Long): Pair<Long, Double>? {
        val l = series[key] ?: return null; val p = l.getOrNull(index(l, time)) ?: return null
        val limit = maxOf(hold, Sensors.catalog()[key]?.let { Renderer.staleAfter(it) } ?: 3000)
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

/** The ways to look at a recording. */
enum class RecordingTab(val label: String) { DIALS("Dials"), CHARTS("Charts"), GRAPHS("Graphs"), REPORT("Report");
    val route = name.lowercase()
    companion object { fun of(screen: String) = entries.firstOrNull { screen.startsWith(it.route + ":") } }
}

/** One recording. The bar at the top stays the same on every tab, and so does the moment you are at. [asked] 0 opens the newest recording. */
@Composable
fun RecordingScreen(core: Core, asked: Long, tab: RecordingTab, go: (RecordingTab) -> Unit, back: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val land = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val list = core.dao.sessions().let { f -> remember { f } }.collectAsStateWithLifecycle(null).value?.filter { it.samples > 0 }; val rec by core.recorder.current.collectAsStateWithLifecycle()
    var picked by rememberSaveable { mutableLongStateOf(asked) }; LaunchedEffect(list == null) { if (picked == 0L) list?.firstOrNull()?.let { picked = it.id } }
    var again by remember { mutableIntStateOf(0) }; var data by remember { mutableStateOf<ReportData?>(null) }; var loading by remember { mutableStateOf(true) }
    LaunchedEffect(picked, again) { if (picked != 0L) { loading = true; data = loadReport(core, picked); loading = false } }
    // Kept here, so turning the phone or changing tabs keeps the place.
    var at by rememberSaveable { mutableLongStateOf(0) }; var speed by rememberSaveable { mutableIntStateOf(0) }; var fast by rememberSaveable { mutableIntStateOf(1) }; var span by rememberSaveable { mutableLongStateOf(60_000) }
    var stretch by rememberSaveable { mutableStateOf(longArrayOf()) }; var page by rememberSaveable { mutableLongStateOf(core.settings.now.lastDashboard) }
    var exporting by remember { mutableStateOf(false) }; val d = data?.takeIf { it.session.id == picked }; val len = d?.length ?: 1
    val plays = tab == RecordingTab.DIALS || tab == RecordingTab.CHARTS; LaunchedEffect(plays) { if (!plays) speed = 0 }
    val life = LocalLifecycleOwner.current
    LaunchedEffect(speed, d) { if (speed > 0 && d != null) life.repeatOnLifecycle(Lifecycle.State.STARTED) { var last = core.clock()
        while (speed > 0) { delay(33); val n = core.clock(); at = (at + (n - last) * speed).coerceAtMost(len); last = n; if (at >= len) speed = 0 } } }
    val view = LocalView.current; DisposableEffect(speed > 0) { view.keepScreenOn = speed > 0; onDispose { view.keepScreenOn = false } }
    fun export(ext: String) { val s = d?.session ?: return; val id = s.id; exporting = true
        scope.launch { try { val f = withContext(Dispatchers.IO) { val f = File(exports(c), Export.fileName(s, ext)); when (ext) { "csv" -> Export.csv(core.dao, id, f); "gpx" -> Export.gpx(core.dao, id, f); else -> Export.json(core.dao, id, f) }; f }
            share(c, listOf(f), when (ext) { "csv" -> "text/csv"; "gpx" -> "application/gpx+xml"; else -> "application/json" }) } finally { exporting = false } } }

    val pick: @Composable () -> Unit = { RecordingPick(list.orEmpty(), picked) { if (it != picked) { picked = it; at = 0; speed = 0; stretch = longArrayOf() } } }
    val more: @Composable () -> Unit = { var open by remember { mutableStateOf(false) }
        if (rec?.id == picked && picked != 0L) TextButton({ again++ }) { Text("Update") }
        Box { TextButton({ open = true }, enabled = d != null && !exporting) { Text("Share ▾") }
            DropdownMenu(open, { open = false }) { for ((t, x) in listOfNotNull("CSV file" to "csv", "JSON file" to "json", if (d?.series?.containsKey("gps.lat") == true) "GPS track" to "gpx" else null)) DropdownMenuItem({ Text(t) }, { open = false; export(x) }) } } }
    val tabs: @Composable (Modifier) -> Unit = { m -> Row(m.selectableGroup()) { RecordingTab.entries.forEach { t -> val on = t == tab
        Box(Modifier.weight(1f).height(44.dp).selectable(on, role = Role.Tab) { go(t) }, contentAlignment = Alignment.Center) { Text(t.label, color = if (on) Accent else Ink2, fontSize = 15.sp, maxLines = 1)
            if (on) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 8.dp).height(2.dp).background(Accent)) } } } }
    Column(Modifier.fillMaxSize()) {
        // Sideways there is no height to spare, so it is all one row.
        if (land) Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) { TextButton(back) { Text("Back") }; pick(); tabs(Modifier.weight(1f)); more() }
        else { Row(Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { TextButton(back) { Text("Back") }; Box(Modifier.weight(1f)) { pick() }; more() }; tabs(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) }
        val inset = Modifier.padding(horizontal = 16.dp)
        if (list?.isEmpty() == true && asked == 0L) { Text("Nothing recorded yet. Tap Record on a dashboard to start.", color = Ink2, modifier = inset.padding(top = 12.dp)); return@Column }
        if (tab == RecordingTab.GRAPHS) { if (picked != 0L) Column(inset.weight(1f).fillMaxWidth()) { key(picked) { GraphsTab(core, picked, again, stretch.takeIf { it.size == 2 }?.let { Stretch(it[0], it[1]) }, at) { s, t -> stretch = longArrayOf(s.from, s.to); at = t } } }; return@Column }
        if (d == null) { if (loading) LinearProgressIndicator(inset.fillMaxWidth()) else Text("That recording is gone.", color = Ink2, modifier = inset); return@Column }
        if (d.series.isEmpty()) { Text("This recording has no readings.", color = Ink2, modifier = inset.padding(top = 12.dp)); return@Column }
        if (tab == RecordingTab.REPORT) { Column(inset.weight(1f)) { ReportTab(d) }; return@Column }
        val saved = core.vehicles.flow.collectAsStateWithLifecycle().value; val vehicle = saved.firstOrNull { it.name.isNotEmpty() && it.name == d.session.vehicle }?.id ?: core.settings.now.vehicle
        val boards = remember(vehicle) { core.dao.dashboards(vehicle) }.collectAsStateWithLifecycle(null).value?.map { it to remember(it.widgets) { it.parsed() } }
        if (tab == RecordingTab.DIALS) Dials(core, remember(d) { SavedSource(d.series, d.events.filter { it.kind == "disconnect" }.map { it.t }, 60_000) }, boards, page, { page = it }, land, Modifier.weight(1f)) { at }
        else Charts(core, d, span, { at }, Modifier.weight(1f)) { speed = 0; at = it.coerceIn(0, len) }

        val gone by remember(d) { derivedStateOf { d.events.lastOrNull { it.t <= at && it.kind in setOf("connect", "disconnect") }?.takeIf { it.kind == "disconnect" } } }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(gone?.let { "REPLAY · Disconnected here: ${it.detail}" } ?: "REPLAY", color = Warn, fontSize = 12.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (tab == RecordingTab.DIALS) boards?.let { b -> val i = b.indexOfFirst { it.first.id == page }.coerceAtLeast(0); Text(b.getOrNull(i)?.first?.name.orEmpty(), color = Ink2, fontSize = 12.sp, lineHeight = 14.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp))
                b.forEachIndexed { n, _ -> Box(Modifier.padding(horizontal = 3.dp).size(6.dp).background(if (n == i) Ink else Color(Colors.STALE), CircleShape)) } } }
        val slider: @Composable (Modifier) -> Unit = { m -> Slider(at.coerceIn(0, len).toFloat(), { at = it.toLong(); speed = 0 }, m.semantics { contentDescription = "Place in the recording" }, valueRange = 0f..len.toFloat()) }
        val play: @Composable () -> Unit = { TextButton({ if (speed == 0) { if (at >= len) at = 0; speed = fast } else speed = 0 }) { Text(if (speed == 0) "Play" else "Pause") }
            TextButton({ fast = when (fast) { 1 -> 4; 4 -> 16; else -> 1 }; if (speed > 0) speed = fast }, Modifier.semantics { contentDescription = "Speed $fast times" }) { Text("$fast×") } }
        val zoom: @Composable () -> Unit = { if (tab == RecordingTab.CHARTS) { TextButton({ span = (span * 2).coerceAtMost(maxOf(60_000, len)) }) { Text("−", fontSize = 20.sp, modifier = Modifier.semantics { contentDescription = "Zoom out" }) }
            TextButton({ span = (span / 2).coerceAtLeast(5_000) }) { Text("+", fontSize = 20.sp, modifier = Modifier.semantics { contentDescription = "Zoom in" }) } } }
        val time: @Composable () -> Unit = { Text("${LogData.clock(at)} of ${LogData.clock(len)}", color = Ink2, fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp)) }
        if (land) Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) { play(); slider(Modifier.weight(1f)); time(); zoom() }
        else { slider(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(36.dp)); Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) { play(); Spacer(Modifier.weight(1f)); zoom(); time() } }
    }
}

/** Your own dashboards, showing the recording. */
@Composable
private fun Dials(core: Core, src: Source, boards: List<Pair<Dashboard, List<Widget>>>?, page: Long, paged: (Long) -> Unit, land: Boolean, m: Modifier, at: () -> Long) {
    if (boards == null) { Box(m); return }
    if (boards.isEmpty()) { Text("This vehicle has no dashboards.", color = Ink2, modifier = m.padding(16.dp)); return }
    val pager = rememberPagerState(remember { boards.indexOfFirst { it.first.id == page }.coerceAtLeast(0) }) { boards.size }; val cat = core.catalog()
    LaunchedEffect(pager.currentPage) { boards.getOrNull(pager.currentPage)?.let { paged(it.first.id) } }
    HorizontalPager(pager, m.fillMaxWidth(), key = { boards[it].first.id }) { i -> PageView(core, boards[i].second, land, null, Modifier.fillMaxSize()) { val t = at(); Frame(src, t, cat, true, null, t) } }
}

@Composable
private fun Charts(core: Core, d: ReportData, span: Long, at: () -> Long, m: Modifier, move: (Long) -> Unit) {
    val dens = LocalDensity.current; val r = remember(dens.density) { Renderer(dens.density) }; val charts = remember(d) { replayCharts(d.series.keys) }; val len = d.length; val cursor = at()
    val end = if (len <= span) maxOf(len, span) else (cursor + span / 2).coerceIn(span, len)
    val drag = rememberDraggableState { px -> move(at() - (px * span / 1000f).toLong()) }
    LazyColumn(m.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { items(charts, { it.id }) { w ->
        Canvas(Modifier.fillMaxWidth().height(150.dp).draggable(drag, Orientation.Horizontal).pointerInput(end, span) { detectTapGestures { p -> val left = 46.dp.toPx(); move(end - span + ((p.x - left) / (size.width - left - 8.dp.toPx()) * span).toLong()) } }) {
            drawIntoCanvas { r.draw(it.nativeCanvas, RectF(0f, 0f, size.width, size.height), w, Frame(d.source, end, core.catalog(), true, null, cursor, span)) }
        }
    } }
}
