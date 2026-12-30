package dev.obdash.ui

import android.content.res.Configuration
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.obdash.Core
import dev.obdash.data.*
import dev.obdash.obd.Link
import dev.obdash.render.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A clock for redraws, only running while the screen is visible. */
@Composable fun ticker(core: Core, everyMs: Long): State<Long> {
    val o = LocalLifecycleOwner.current; val t = remember { mutableLongStateOf(core.clock()) }
    LaunchedEffect(o, everyMs) { o.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { t.longValue = core.clock(); delay(everyMs) } } }
    return t
}

internal class Draft(val dashboard: Dashboard, widgets: List<Widget>) { var widgets by mutableStateOf(widgets); var name by mutableStateOf(dashboard.name); var selected by mutableStateOf<Long?>(null) }

@Composable
fun DashboardScreen(core: Core, go: (String) -> Unit) {
    val prefs by core.settings.flow.collectAsStateWithLifecycle(); key(prefs.vehicle) { Pages(core, prefs.vehicle, go) }
}

@Composable
private fun Pages(core: Core, vehicle: Long, go: (String) -> Unit) {
    // The flow can still hold the last vehicle's pages for a moment after switching.
    val list = core.pages.collectAsStateWithLifecycle(null).value?.takeIf { l -> l.isNotEmpty() && l.all { it.vehicle == vehicle } }
    val pages = list?.map { it to remember(it.widgets) { it.parsed() } } ?: return
    val land = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var draft by remember { mutableStateOf<Draft?>(null) }; var config by remember { mutableStateOf<Widget?>(null) }; var adding by remember { mutableStateOf(false) }
    val pager = rememberPagerState(remember { pages.indexOfFirst { it.first.id == core.settings.now.lastDashboard }.coerceAtLeast(0) }) { pages.size }
    val scope = rememberCoroutineScope(); val haptic = LocalHapticFeedback.current
    var jumpTo by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(pages.size, jumpTo) { jumpTo?.let { if (it < pages.size) { pager.scrollToPage(it); jumpTo = null } } }

    // Only the page in front is asked for; that is what keeps its sample rate high.
    LaunchedEffect(pager.settledPage, pages, draft?.widgets, land) {
        val p = pages.getOrNull(pager.settledPage) ?: return@LaunchedEffect
        if (draft == null) core.settings.dashboard(p.first.id)
        core.engine.show("phone", (draft?.widgets ?: p.second).filter { it.cell(land) != Presets.HIDDEN }.flatMap { it.sensors }.toSet())
    }
    DisposableEffect(draft != null) { core.editing = draft != null; onDispose { core.editing = false } }
    var choosing by remember { mutableStateOf(false) }; var renaming by remember { mutableStateOf<Dashboard?>(null) }
    fun save() { val d = draft ?: return; scope.launch { core.dao.save(Dashboard.of(d.name.ifBlank { "Dashboard" }, d.dashboard.position, d.widgets, d.dashboard.id, d.dashboard.vehicle)); draft = null } }
    BackHandler(draft != null) { draft = null }

    Column(Modifier.fillMaxSize()) {
        val d = draft
        if (d == null) StatusBar(core, pages.getOrNull(pager.currentPage)?.first?.name ?: "", go, { renaming = pages.getOrNull(pager.currentPage)?.first }) { choosing = true } else EditBar(d, land, { draft = null }, { adding = true }, ::save, if (pages.size > 1) ({ scope.launch { core.dao.deleteDashboard(d.dashboard.id); draft = null } }) else null)
        val offer = core.offer.collectAsStateWithLifecycle().value
        if (d == null && offer != null && offer.vehicle == vehicle) Column(Modifier.fillMaxWidth().background(Tile).padding(horizontal = 12.dp, vertical = 4.dp)) {
            Text(if (offer.known > 0) "CLUNK knows ${offer.known} extra sensors for this ${offer.about ?: "vehicle"}." else "This ${offer.about ?: "vehicle"} may have more sensors than the standard ones. CLUNK can look for them while it is parked.", color = Ink, fontSize = 13.sp)
            Row { TextButton({ core.offerSeen(); go("find") }) { Text("Show me") }; TextButton({ core.offerSeen() }) { Text("No thanks", color = Ink2) } } }
        HorizontalPager(pager, Modifier.weight(1f), userScrollEnabled = d == null, key = { pages[it].first.id }) { i ->
            val (dash, saved) = pages[i]; val editing = d != null && d.dashboard.id == dash.id
            PageView(core, if (editing) d.widgets else saved, land, if (editing) d else null, Modifier.fillMaxSize().pointerInput(dash, editing) {
                if (!editing) detectTapGestures(onLongPress = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); draft = Draft(dash, saved) }) else detectTapGestures { d.selected = null }
            })
        }
        // Always present while editing: if it came and went, the page would change size under the finger and end the drag.
        if (d != null) Row(Modifier.fillMaxWidth().height(48.dp).background(Tile).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            val w = d.widgets.firstOrNull { it.id == d.selected }
            if (w == null) Text("Drag to move, drag the corner to resize, tap for options", color = Ink2, fontSize = 13.sp) else {
                fun set(n: Widget) { d.widgets = d.widgets.map { if (it.id == n.id) n else it } }
                TextButton({ config = w }) { Text("Edit") }
                TextButton({ set(w.copy(locked = !w.locked)) }) { Text(if (w.locked) "Unlock" else "Lock") }
                TextButton({ d.widgets = d.widgets.filter { it.id != w.id }; d.selected = null }, enabled = !w.locked) { Text("Remove") }
            }
        } else Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(dev.obdash.BuildConfig.VERSION_NAME, color = Ink2, fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.align(Alignment.CenterEnd))
            if (pages.size > 1) Row { repeat(pages.size) { Box(Modifier.padding(horizontal = 3.dp).size(6.dp).clip(CircleShape).background(if (it == pager.currentPage) Ink else Color(Colors.STALE))) } }
        }
    }
    if (choosing) AlertDialog({ choosing = false }, { TextButton({ choosing = false }) { Text("Cancel") } }, title = { Text("Add dashboard") }, text = { Column {
        Presets.Page.entries.forEach { p -> TextButton({ choosing = false; val n = pages.size; scope.launch { core.addDashboard(p); jumpTo = n } }, Modifier.fillMaxWidth()) { Text(p.label, Modifier.fillMaxWidth()) } }
        Text("Sensors your vehicle does not report are left out.", color = Ink2, fontSize = 13.sp) } })
    renaming?.let { p -> NameDialog("Rename dashboard", p.name, "Name", { renaming = null }) { scope.launch { core.dao.save(p.copy(name = it.ifBlank { "Dashboard" })) } } }
    val d = draft
    if (d != null && config != null) WidgetEditor(core, config!!, false, { config = null }) { n -> d.widgets = d.widgets.map { if (it.id == n.id) n else it }; config = null }
    if (d != null && adding) {
        val id = (d.widgets.maxOfOrNull { it.id } ?: 0) + 1
        WidgetEditor(core, Widget(id, Kind.DIGITAL, listOf("010C"), Presets.HIDDEN, Presets.HIDDEN), true, { adding = false }) { n ->
            val (pw, ph) = when (n.kind) { Kind.DIGITAL -> 4 to 3; Kind.GAUGE -> 6 to 6; Kind.CHART, Kind.TABLE -> 12 to 6 }; val (lw, lh) = when (n.kind) { Kind.DIGITAL -> 5 to 4; Kind.GAUGE -> 7 to 7; Kind.CHART, Kind.TABLE -> 12 to 6 }
            val p = Grid.freeSpot(d.widgets, false, pw, ph); val l = Grid.freeSpot(d.widgets, true, lw, lh)
            if ((if (land) l else p) != null) { d.widgets += n.copy(portrait = p ?: Presets.HIDDEN, landscape = l ?: Presets.HIDDEN); d.selected = n.id; adding = false }
        }
    }
}

/** The same letters as on the car screen. */
private val Wordmark = androidx.compose.ui.text.TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)),
    textGeometricTransform = androidx.compose.ui.text.style.TextGeometricTransform(skewX = -.2f))

@Composable
private fun StatusBar(core: Core, name: String, go: (String) -> Unit, rename: () -> Unit, addPage: () -> Unit) {
    val link by core.engine.link.collectAsStateWithLifecycle(); val rec by core.recorder.current.collectAsStateWithLifecycle()
    val now by ticker(core, 1000); var menu by remember { mutableStateOf(false) }; val l = link
    val vs by core.vehicles.flow.collectAsStateWithLifecycle(); val demo by core.demo.collectAsStateWithLifecycle(); val prefs by core.settings.flow.collectAsStateWithLifecycle(); val vehicle = remember(vs, demo, prefs.vehicle) { core.vehicleTitle() }
    // Upright it has a line of its own. Sideways there is no height to spare, but room beside the page's name.
    val land = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE; val car = if (land) vehicle else ""
    if (!land && vehicle.isNotEmpty()) Text(vehicle, Modifier.fillMaxWidth().clickable { go("vehicles") }.padding(start = 12.dp, end = 12.dp, top = 4.dp), color = Ink, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("CLUNK", color = Color(Colors.LOGO), fontSize = 17.sp, maxLines = 1, softWrap = false, style = Wordmark); Spacer(Modifier.width(10.dp))
                Text(if (car.isEmpty() || car == name) name else "$car · $name", color = Ink, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            val rate = if (l is Link.Connected) core.catalog().values.filter { !it.isDerived && it.key.substringAfter(".", "v") == "v" }.sumOf { core.engine.live.series(it.key)?.rate(now) ?: 0.0 } else 0.0
            Text(linkText(l, now) + if (l is Link.Connected) " · %.0f readings/s".format(rate) else "", color = if (l is Link.Connected) Ink2 else Warn, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        when (l) {
            is Link.Waiting, is Link.NoVehicle -> TextButton({ core.engine.retryNow() }) { Text("Retry") }
            is Link.Blocked -> TextButton({ if ("Bluetooth is off" in l.why) core.engine.retryNow() else go("setup") }) { Text(if ("Bluetooth is off" in l.why) "Retry" else "Fix") }
            else -> Unit
        }
        val r = rec
        TextButton({ core.toggleRecording() }, Modifier.semantics { contentDescription = if (r != null) "Stop recording" else "Start recording" }) {
            Box(Modifier.size(12.dp).clip(if (r != null) RoundedCornerShape(2.dp) else CircleShape).background(Color(0xFFEB6263))); Spacer(Modifier.width(6.dp))
            Text(if (r != null) { val s = maxOf(0, (now - r.startElapsed) / 1000); "%d:%02d".format(s / 60, s % 60) } else "Record", color = Ink)
        }
        Box {
            TextButton({ menu = true }, Modifier.semantics { contentDescription = "Menu" }) { Text("⋮", color = Ink, fontSize = 20.sp) }
            DropdownMenu(menu, { menu = false }) {
                for ((t, s) in listOf("Trouble codes" to "codes", "Recordings" to "history", "Graphs" to "graphs:0", "Sensors" to "sensors", "Acceleration timing" to "timing", "Settings" to "settings")) DropdownMenuItem({ Text(t) }, { menu = false; go(s) })
                DropdownMenuItem({ Text("Rename dashboard") }, { menu = false; rename() })
                DropdownMenuItem({ Text("Add dashboard") }, { menu = false; addPage() })
            }
        }
    }
}

@Composable
private fun EditBar(d: Draft, land: Boolean, cancel: () -> Unit, add: () -> Unit, save: () -> Unit, delete: (() -> Unit)?) {
    var renaming by remember { mutableStateOf(false) }; var sure by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(Tile), verticalAlignment = Alignment.CenterVertically) {
        TextButton(cancel) { Text("Cancel") }
        Column(Modifier.weight(1f).clickable { renaming = true }, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(d.name, color = Ink, fontSize = 15.sp, maxLines = 1); Text((if (land) "Landscape" else "Portrait") + " layout · tap to rename", color = Ink2, fontSize = 11.sp, maxLines = 1)
        }
        TextButton(add) { Text("Add") }; Button(save, Modifier.padding(end = 8.dp)) { Text("Done") }
    }
    if (renaming) AlertDialog({ renaming = false }, { TextButton({ renaming = false }) { Text("OK") } }, title = { Text("Dashboard") },
        text = { Column { OutlinedTextField(d.name, { d.name = it.take(40) }, singleLine = true, label = { Text("Name") }); if (delete != null) TextButton({ if (sure) delete() else sure = true }) { Text(if (sure) "Tap again to delete this dashboard" else "Delete dashboard", color = Color(0xFFEB6263)) } } })
}

@Composable
internal fun PageView(core: Core, ws: List<Widget>, land: Boolean, edit: Draft?, m: Modifier, replay: (() -> Frame)? = null) {
    val tick by ticker(core, 66); val spoken by ticker(core, 2000); val dens = LocalDensity.current; val r = remember(dens.density) { Renderer(dens.density) }
    val link by core.engine.link.collectAsStateWithLifecycle(); val info by core.engine.info.collectAsStateWithLifecycle(); val src = remember { LiveSource(core.engine.live) }
    BoxWithConstraints(m.padding(horizontal = 4.dp)) {
        val area = RectF(0f, 0f, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat()); val gap = with(dens) { 2.dp.toPx() }
        val shown = ws.filter { it.cell(land) != Presets.HIDDEN }
        if (shown.isEmpty()) Text(if (edit != null) "Tap Add to place a sensor" else "Empty dashboard. Press and hold to edit.", color = Ink2, modifier = Modifier.align(Alignment.Center))
        for (w in shown) key(w.id) {
            val box = cellRect(area, w.cell(land), land, gap)!!
            Box(Modifier.offset { IntOffset(box.left.roundToInt(), box.top.roundToInt()) }.size(with(dens) { box.width().toDp() }, with(dens) { box.height().toDp() })
                .semantics { spoken; contentDescription = w.sensors.mapNotNull { core.catalog()[it] }.joinToString { s -> s.name + " " + (androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { if (replay != null) replay().let { it.source.show(s, it.cursor ?: it.now) } else src.show(s, tick) }?.let { dev.obdash.obd.Units.text(s, it.second) } ?: "no data") } }
                .then(if (edit != null) Modifier.pointerInput(w.id, land) { detectTapGestures { edit.selected = w.id } } else Modifier)) {
                Canvas(Modifier.fillMaxSize()) {
                    val f = replay?.invoke() ?: Frame(src, tick, core.catalog(), link is Link.Connected, info?.supported)
                    drawIntoCanvas { r.draw(it.nativeCanvas, RectF(0f, 0f, size.width, size.height), w, f) }
                }
                if (edit != null) Handles(edit, w, land, area)
            }
        }
    }
}

@Composable
private fun BoxScope.Handles(edit: Draft, w: Widget, land: Boolean, area: RectF) {
    val sel = edit.selected == w.id
    val cw = area.width() / Grid.cols(land); val ch = area.height() / Grid.rows(land)
    fun Modifier.dragCells(apply: (Cell, Int, Int) -> Cell) = pointerInput(w.id, w.locked, land, area) {
        if (w.locked) return@pointerInput
        var start = w.cell(land); var x = 0f; var y = 0f
        detectDragGestures(onDragStart = { edit.selected = w.id; start = edit.widgets.first { it.id == w.id }.cell(land); x = 0f; y = 0f }) { c, by ->
            c.consume(); x += by.x; y += by.y
            Grid.place(edit.widgets, w.id, apply(start, (x / cw).roundToInt(), (y / ch).roundToInt()), land)?.let { edit.widgets = it }
        }
    }
    Box(Modifier.fillMaxSize().border(if (sel) 2.dp else 1.dp, if (sel) Accent else Color(0xFF555555), RoundedCornerShape(10.dp)).dragCells { c, dx, dy -> c.copy(x = c.x + dx, y = c.y + dy) })
    if (w.locked) Text("Locked", color = Ink, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Color(0xCC000000), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
    else Box(Modifier.align(Alignment.BottomEnd).size(40.dp).dragCells { c, dx, dy -> c.copy(w = minOf(c.w + dx, Grid.cols(land) - c.x), h = minOf(c.h + dy, Grid.rows(land) - c.y)) }.semantics { contentDescription = "Resize" }, contentAlignment = Alignment.BottomEnd) {
        Box(Modifier.padding(4.dp).size(18.dp).clip(RoundedCornerShape(topStart = 18.dp, bottomEnd = 8.dp)).background(if (sel) Accent else Color(0xFF777777)))
    }
}
