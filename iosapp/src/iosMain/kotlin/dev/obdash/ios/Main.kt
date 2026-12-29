package dev.obdash.ios

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.ComposeUIViewController
import dev.obdash.data.Presets
import dev.obdash.data.Widget
import dev.obdash.gfx.RectF
import dev.obdash.obd.*
import dev.obdash.render.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.UIKit.UIApplication
import platform.UIKit.UIViewController

private val core by lazy { Core() }
private val Ink get() = Color(Colors.INK); private val Ink2 get() = Color(Colors.INK2); private val Back get() = Color(Colors.PAGE); private val Tile get() = Color(Colors.TILE); private val Accent get() = Color(Colors.BANK1); private val Warn get() = Color(Colors.WARN)

fun mainViewController(): UIViewController = ComposeUIViewController { App() }
fun leaving() = core.leaving()

private fun linkText(l: Link, now: Long): String = when (l) {
    is Link.Connected -> l.info.protocolName
    is Link.Connecting -> if (l.attempt > 1) "Connecting, try ${l.attempt}" else "Connecting"
    is Link.NoVehicle -> l.why + (l.volts?.let { " (battery ${Units.format(it, 1)} V)" } ?: "") + ". Is the ignition on?"
    is Link.Waiting -> "${l.why}. Retrying in ${maxOf(0, (l.retryAt - now + 999) / 1000)} s"
    is Link.Blocked -> l.why
    Link.Idle -> "Not connected"
}

@Composable private fun ticker(ms: Long): State<Long> = produceState(now()) { while (true) { delay(ms); value = now() } }

@Composable private fun App() {
    val s by core.saved.collectAsState(); val demo by core.demo.collectAsState(); var at by remember { mutableStateOf("dash") }; val problem by core.problem.collectAsState()
    val colors = if (Colors.look.dark) darkColorScheme(primary = Accent, background = Back, surface = Tile, onSurface = Ink, onBackground = Ink, onSurfaceVariant = Ink2) else lightColorScheme(primary = Accent, background = Back, surface = Tile, onSurface = Ink, onBackground = Ink, onSurfaceVariant = Ink2)
    MaterialTheme(colors) { key(s.look, s.theme) { Column(Modifier.fillMaxSize().background(Back).safeDrawingPadding()) {
        val setup = s.adapter == null && !demo; val show = at == "dash" && !setup
        // The screen stays on while the gauges are in front.
        LaunchedEffect(show) { UIApplication.sharedApplication.idleTimerDisabled = show }
        if (demo) Row(Modifier.fillMaxWidth().background(Color(0xFFFBB315)).clickable { core.connect(core.saved.value.adapter, false) }.padding(horizontal = 12.dp, vertical = 4.dp)) { Text("DEMO DATA, not your vehicle", color = Color.Black, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text("Exit demo", color = Color.Black, fontSize = 13.sp) }
        problem?.let { Text(it, color = Warn, modifier = Modifier.fillMaxWidth().clickable { core.problem.value = null }.padding(12.dp)) }
        if (setup) Setup() else when (at) { "codes" -> Codes { at = "dash" }; "settings" -> Choices(s) { at = "dash" }; else -> Dash(s) { at = it } }
    } } }
}

@Composable private fun Setup() {
    val bt = core.bluetooth; val found by bt.found.collectAsState(); val state by bt.state.collectAsState()
    DisposableEffect(Unit) { bt.scan(true); onDispose { bt.scan(false) } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Choose your adapter", fontSize = 22.sp, color = Ink)
        Text("Plug the adapter into the vehicle and turn the ignition on. It needs Bluetooth LE: iPhones cannot use adapters that only have classic Bluetooth. Do not pair it in the iPhone's Settings.", color = Ink2)
        val p = state.let { bt.problem() }
        Text(p ?: if (found.isEmpty()) "Looking for adapters…" else "Tap your adapter. Often it is called OBDII, V-LINK, Vgate or VEEPEAK.", color = if (p != null) Warn else Ink)
        found.forEach { f -> Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Tile).clickable { core.choose(f) }.padding(14.dp)) { Text(f.name, color = Ink, modifier = Modifier.weight(1f)); Text("${f.signal} dBm", color = Ink2, fontSize = 13.sp) } }
        HorizontalDivider(color = Color(Colors.GRID)); TextButton({ core.connect(null, true) }) { Text("Try it with demo data") }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun Dash(s: Saved, go: (String) -> Unit) {
    val link by core.engine.link.collectAsState(); val info by core.engine.info.collectAsState(); val demo by core.demo.collectAsState(); val rec by core.recording.collectAsState()
    val pages = remember(s.pages, info, demo) { core.pages() }; val pager = rememberPagerState(s.page.coerceIn(0, maxOf(0, pages.size - 1))) { pages.size }; var menu by remember { mutableStateOf(false) }; val slow by ticker(1000)
    LaunchedEffect(pager.settledPage) { if (core.saved.value.page != pager.settledPage) core.change { it.copy(page = pager.settledPage) } }
    BoxWithConstraints(Modifier.fillMaxSize()) { val land = maxWidth > maxHeight
        LaunchedEffect(pager.currentPage, pages, land) { core.engine.show("phone", pages.getOrNull(pager.currentPage)?.widgets.orEmpty().filter { it.cell(land) != Presets.HIDDEN }.flatMap { it.sensors }.toSet()) }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(pages.getOrNull(pager.currentPage)?.name ?: "CLUNK", color = Ink); Text(linkText(link, slow), color = if (link is Link.Connected) Ink2 else Warn, fontSize = 12.sp) }
                TextButton({ core.record() }) { Text(if (rec != null) "■ Stop" else "● Record", color = Color(0xFFE5645D)) }
                Box { TextButton({ menu = true }, Modifier.semantics { contentDescription = "Menu" }) { Text("⋮", color = Ink, fontSize = 20.sp) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Trouble codes") }, { menu = false; go("codes") }); DropdownMenuItem({ Text("Settings") }, { menu = false; go("settings") })
                        DropdownMenuItem({ Text("Change adapter") }, { menu = false; core.forget() })
                        if (link !is Link.Connected) DropdownMenuItem({ Text("Try again now") }, { menu = false; core.engine.retryNow() }) } }
            }
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { i -> pages.getOrNull(i)?.let { Gauges(it.widgets, land, link is Link.Connected, info) } }
            Row(Modifier.fillMaxWidth().padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) { repeat(pages.size) { Box(Modifier.size(6.dp).clip(CircleShape).background(if (it == pager.currentPage) Ink else Color(Colors.STALE))) } }
        }
    }
}

/** A page, drawn by the same code as on Android. */
@Composable private fun Gauges(ws: List<Widget>, land: Boolean, on: Boolean, info: AdapterInfo?) {
    val tick by ticker(66); val d = LocalDensity.current.density; val r = remember(d) { Renderer(d) }; val src = remember { LiveSource(core.engine.live) }; val spoken by ticker(2000); val cat = core.catalog()
    val words = remember(spoken, ws) { ws.flatMap { it.sensors }.distinct().mapNotNull { cat[it] }.joinToString { s -> s.name + " " + (src.show(s, spoken)?.let { Units.text(s, it.second) } ?: "no data") } }
    Canvas(Modifier.fillMaxSize().padding(horizontal = 4.dp).semantics { contentDescription = words }) {
        val f = Frame(src, tick, cat, on, info?.supported)
        drawIntoCanvas { drawPage(dev.obdash.gfx.Canvas(it.nativeCanvas), RectF(0f, 0f, size.width, size.height), ws, land, r, f, 2 * d) }
    }
}

@Composable private fun Titled(title: String, back: () -> Unit, body: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize()) {
    Row(verticalAlignment = Alignment.CenterVertically) { TextButton(back) { Text("‹ Back") }; Text(title, fontSize = 18.sp, color = Ink) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = body)
}

@Composable private fun Codes(back: () -> Unit) = Titled("Trouble codes", back) {
    val scope = rememberCoroutineScope(); var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }; var scan by remember { mutableStateOf<CodeScan?>(null) }
    Button({ busy = true; error = null; scope.launch { try { scan = core.engine.scanCodes() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message }; busy = false } }, enabled = !busy) { Text(if (busy) "Reading…" else "Read codes") }
    error?.let { Text(it, color = Warn) }
    scan?.let { c -> DtcKind.entries.forEach { k -> val l = c.codes.filter { it.kind == k }
        Text(k.label, color = Ink, fontSize = 16.sp)
        // No answer is never the same as no codes.
        c.unanswered[k]?.let { Text("Not known: $it", color = Warn) } ?: if (l.isEmpty()) Text("No codes", color = Ink2) else l.forEach { Text("${it.code}  ${it.text}", color = Ink) }
    }
        c.freezeFrames.forEach { f -> Text("Freeze frame for ${f.code}", color = Ink, fontSize = 16.sp); f.values.forEach { (s, v) -> Text("${s.name}: ${Units.text(s, v)}", color = Ink2) } } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun <T> Pick(title: String, all: List<T>, now: T, name: (T) -> String, set: (T) -> Unit) { Text(title, color = Ink2, fontSize = 13.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { all.forEach { FilterChip(it == now, { set(it) }, { Text(name(it)) }) } } }

@Composable private fun Choices(s: Saved, back: () -> Unit) = Titled("Settings", back) {
    Pick("Look", Colors.Look.entries, Colors.look, { it.label }) { x -> core.change { it.copy(look = x.name) } }
    Pick("Colors", Colors.Theme.entries.filter { it != Colors.Theme.CUSTOM }, Colors.theme, { it.label }) { x -> core.change { it.copy(theme = x.name) } }
    Pick("Gauge style", GaugeStyle.entries, GaugeStyle.now, { it.label }) { x -> core.change { it.copy(gauges = x.name) } }
    Pick("Reading speed", PollSpeed.entries, s.speed, { it.label }) { x -> core.change { it.copy(speed = x) } }
    Units.choices.forEach { c -> Pick(c.name, c.units, s.units[c.key] ?: c.units[0], { it }) { x -> core.change { it.copy(units = it.units + (c.key to x)) } } }
    Text("Recordings are CSV files. Find them in the Files app, under On My iPhone, CLUNK.", color = Ink2, fontSize = 13.sp)
    Text("CLUNK for iPhone is an early preview. Free and open source under the GPL-3.0, with no warranty.", color = Ink2, fontSize = 13.sp)
}
