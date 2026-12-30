package dev.obdash.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.obdash.Core
import dev.obdash.bt.Bt
import dev.obdash.data.*
import dev.obdash.obd.Link
import dev.obdash.obd.Units
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** On a tablet, lists stay narrow enough to read across. [wide] is for charts, which use all the room there is. */
@Composable
fun Titled(title: String, back: (() -> Unit)?, wide: Boolean = false, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize().wrapContentWidth().widthIn(max = if (wide) Dp.Infinity else 720.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
    Row(Modifier.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) { if (back != null) TextButton(back) { Text("Back") }; Text(title, fontSize = 20.sp, color = Ink) }
    content()
}

@Composable internal fun Card(m: Modifier = Modifier, c: @Composable ColumnScope.() -> Unit) = Column(m.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp)).background(Tile).padding(12.dp), content = c)
internal fun date(t: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t))

fun share(c: Context, files: List<File>, mime: String) {
    val uris = ArrayList(files.map { FileProvider.getUriForFile(c, c.packageName + ".files", it) })
    val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uris[0]).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = android.content.ClipData.newRawUri("", uris[0]) }
    c.startActivity(Intent.createChooser(i, null))
}
fun exports(c: Context) = File(c.cacheDir, "exports").apply { mkdirs(); listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() } }

private data class Found(val address: String, val name: String, val paired: Boolean, val addressType: Int = Bt.UNKNOWN)

@SuppressLint("MissingPermission")
@Composable
fun SetupScreen(core: Core, canLeave: Boolean, done: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }; LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val granted = remember(tick) { Bt.hasPermission(c) }; val on = remember(tick) { Bt.adapter(c)?.isEnabled == true }
    val found = remember { mutableStateMapOf<String, Found>() }; var scanning by remember { mutableStateOf(false) }
    val steps = remember { mutableStateListOf<String>() }; var testing by remember { mutableStateOf<Found?>(null) }; var failed by remember { mutableStateOf<Found?>(null) }; var job by remember { mutableStateOf<Job?>(null) }
    // An LE adapter stops announcing itself while connected, so the current one has to be listed from memory.
    LaunchedEffect(granted, on, tick) { core.settings.now.adapter?.let { found[it.address] = Found(it.address, it.name, false, it.addressType) }
        if (granted && on) runCatching { Bt.adapter(c)!!.bondedDevices.forEach { found[it.address] = Found(it.address, it.name ?: it.address, true) } } }
    if (scanning) DisposableEffect(Unit) {
        val s = Bt.adapter(c)?.bluetoothLeScanner
        val cb = object : ScanCallback() { override fun onScanResult(t: Int, r: ScanResult) { val n = r.device.name ?: r.scanRecord?.deviceName ?: return; if (r.device.address !in found) found[r.device.address] = Found(r.device.address, n, false, if (android.os.Build.VERSION.SDK_INT >= 35) r.device.addressType else Bt.UNKNOWN) } }
        runCatching { s?.startScan(cb) }; onDispose { runCatching { s?.stopScan(cb) } }
    }
    LaunchedEffect(scanning) { if (scanning) { delay(20_000); scanning = false } }
    fun choose(f: Found) { job?.cancel(); scanning = false; steps.clear(); failed = null; testing = f
        job = scope.launch {
            core.release(); var kind = f.addressType
            val r = withContext(Dispatchers.IO) { Bt.probe(c, f.address, f.addressType, { kind = it }) { s -> scope.launch { steps += s } } }
            testing = null
            if (r != null) { core.settings.adapter(SavedAdapter(f.address, f.name, r.first, kind)); core.useAdapter(); done() } else failed = f
        } }
    Titled("Choose your adapter", if (canLeave) ({ job?.cancel(); if (core.settings.now.adapter != null) core.useAdapter(); done() }) else null) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Plug the adapter into the vehicle and pair it in Bluetooth settings first. After this, the app reconnects on its own.", color = Ink2)
            Spacer(Modifier.height(8.dp))
            when {
                !granted -> Card { Text("The app needs the Nearby devices permission to reach the adapter.", color = Ink); Button({ ask.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.POST_NOTIFICATIONS)) }) { Text("Allow") }
                    TextButton({ c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + c.packageName))) }) { Text("Open app settings") } }
                !on -> Card { Text("Bluetooth is off.", color = Ink); Button({ c.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("Open Bluetooth settings") } }
                else -> {
                    if (steps.isNotEmpty()) Card { steps.forEach { Text(it, color = Ink) }; if (testing != null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                        failed?.let { f -> Text("Could not confirm an ELM327 adapter. Check that the ignition is on and no other app is connected to it.", color = Warn, modifier = Modifier.padding(top = 6.dp))
                            Row { TextButton({ choose(f) }) { Text("Try again") }; TextButton({ core.settings.adapter(SavedAdapter(f.address, f.name, Bt.order(Bt.adapter(c)!!.getRemoteDevice(f.address))[0])); core.useAdapter(); done() }) { Text("Use it anyway") } } } }
                    val likely = Regex("obd|elm|vlink|v-link|veepeak|vgate|carista|link|icar|scan", RegexOption.IGNORE_CASE)
                    found.values.sortedWith(compareBy({ !likely.containsMatchIn(it.name) }, { !it.paired }, { it.name })).forEach { f ->
                        Card(Modifier.clickable(enabled = testing == null) { choose(f) }) { Text(f.name, color = Ink, fontSize = 16.sp); Text(if (f.address == core.settings.now.adapter?.address) "In use now" else if (f.paired) "Paired" else "Nearby, Bluetooth LE", color = Ink2, fontSize = 12.sp) }
                    }
                    if (found.isEmpty()) Text("No paired devices yet.", color = Ink2)
                    Row { TextButton({ c.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("Pair a new one") }; TextButton({ scanning = !scanning }) { Text(if (scanning) "Searching…" else "Search for LE adapters") } }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            TextButton({ core.setDemo(true); done() }) { Text("Try it with demo data") }
        }
    }
}

@Composable
fun SensorsScreen(core: Core, custom: () -> Unit, back: () -> Unit) {
    val info by core.engine.info.collectAsStateWithLifecycle(); val prefs by core.settings.flow.collectAsStateWithLifecycle(); val now by ticker(core, 500); val i = info
    val all = remember(i, prefs) { core.available() }
    // Reading everything at once shows what each sensor returns; it slows each one down, so only while this screen is open.
    LaunchedEffect(all.size) { core.engine.show("phone", all.map { it.key }.toSet()) }
    Titled("Sensors", back) {
        Text(if (i == null) "Not connected yet, so this lists every sensor the app knows." else "${all.size} readings CLUNK can get from this vehicle. Checked ones are saved in recordings." + (if (prefs.dataLog > 0) " The data log is on, so all of them are." else ""), color = Ink2)
        TextButton(custom) { Text("Custom sensors") }
        LazyColumn { items(all, { it.key }) { s ->
            val v = now.let { core.engine.live.series(s.key) }; val last = v?.lastValue(); val always = s.isGps || prefs.dataLog > 0; val on = always || s.key in prefs.logged
            Row(Modifier.fillMaxWidth().clickable(enabled = !always) { core.settings.logged(if (on) prefs.logged - s.key else prefs.logged + s.key) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(on, null, Modifier.padding(8.dp)); Column(Modifier.weight(1f)) { Text(s.name, color = Ink); Text(s.key, color = Ink2, fontSize = 11.sp) }
                Column(Modifier.padding(start = 12.dp), horizontalAlignment = Alignment.End) { Text(last?.let { Units.text(s, it.second) } ?: "—", color = if (last != null && now - last.first < 7000) Ink else Ink2); Text("%.1f per s".format(v?.rate(now) ?: 0.0), color = Ink2, fontSize = 11.sp) }
            }
        } }
    }
}

@Composable
fun CodesScreen(core: Core, back: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val link by core.engine.link.collectAsStateWithLifecycle(); val scans by core.dao.scans().collectAsStateWithLifecycle(emptyList())
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }; var openId by remember { mutableStateOf<Long?>(null) }
    Titled("Trouble codes", back) {
        var sure by remember { mutableStateOf(false) }
        if (sure) AlertDialog({ sure = false }, { TextButton({ sure = false; busy = true; error = null; scope.launch { runCatching { core.clearCodes() }.onSuccess { error = it }.onFailure { error = "Not confirmed: ${it.message}. Read the codes again to see what is there." }; openId = null; busy = false } }) { Text("Clear codes", color = Color(0xFFEB6263)) } },
            dismissButton = { TextButton({ sure = false }) { Text("Keep them") } }, title = { Text("Clear all codes?") },
            text = { Text("This also erases the freeze frames and resets the emissions self-tests, which then take days of driving to finish. If you are still chasing a fault, keep them: they are the evidence.\n\nThe engine must be off with the ignition on. A scan is saved here first.") })
        Text("Reads stored, pending and permanent codes, freeze frames, emissions readiness and misfire counts.", color = Ink2)
        Button({ busy = true; error = null; scope.launch { runCatching { core.scan() }.onFailure { error = "Scan failed: ${it.message}. This does not mean there are no codes." }.onSuccess { openId = null }; busy = false } }, Modifier.padding(vertical = 8.dp), enabled = !busy && link is Link.Connected) { Text(if (busy) "Working" else "Read codes") }
        TextButton({ sure = true }, enabled = !busy && link is Link.Connected) { Text("Clear codes") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()); if (link !is Link.Connected) Text("Connect to the vehicle to read codes. Saved scans are below.", color = Warn)
        error?.let { Text(it, color = Warn) }
        val at = androidx.compose.foundation.lazy.rememberLazyListState(); LaunchedEffect(scans.firstOrNull()?.id) { at.scrollToItem(0) }
        LazyColumn(state = at) { items(scans, { it.id }) { s ->
            val open = openId?.let { it == s.id } ?: (s == scans.first())
            Card(Modifier.clickable { openId = if (open) -1 else s.id }) {
                Row { Text(date(s.takenAt) + if (s.demo) " · DEMO" else "", color = Ink, modifier = Modifier.weight(1f)); if (open) TextButton({ val f = File(exports(c), (if (s.demo) "DEMO-" else "") + "codes-${s.id}.txt"); f.writeText(s.body); share(c, listOf(f), "text/plain") }) { Text("Share") } }
                if (open) Text(s.body.trim(), color = Ink2, fontSize = 14.sp)
            }
        } }
    }
}

@Composable
fun HistoryScreen(core: Core, back: () -> Unit, open: (Long) -> Unit) {
    val list by core.dao.sessions().collectAsStateWithLifecycle(null); var sure by remember { mutableStateOf<Long?>(null) }; val cur by core.recorder.current.collectAsStateWithLifecycle()
    Titled("Recordings", back) {
        if (list?.isEmpty() == true) Text("Nothing recorded yet. Tap Record on a dashboard to start.", color = Ink2)
        LazyColumn { items(list ?: emptyList(), { it.id }) { s -> val live = cur?.id == s.id
            Card(Modifier.clickable { open(s.id) }) { Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) {
                Text(date(s.startedAt) + if (s.demo) " · DEMO" else "", color = Ink)
                val m = (s.lastT ?: 0) / 1000; Text(listOfNotNull(if (live) "Recording now" else null, "%d:%02d long".format(m / 60, m % 60), "${s.samples} readings", if (s.auto) "automatic" else null, if (s.drops > 0) "${s.drops} disconnects" else null, s.vehicle.ifEmpty { null }).joinToString(" · "), color = Ink2, fontSize = 13.sp) }
                if (!live) TextButton({ if (sure == s.id) core.launch { core.dao.deleteSession(s.id) } else sure = s.id }) { Text(if (sure == s.id) "Tap to confirm" else "Delete", color = if (sure == s.id) Color(0xFFEB6263) else Ink2) } } }
        } }
    }
}

/** The background and the colors are separate, so every theme works on each background. */
@Composable
private fun ThemeCard(core: Core, p: dev.obdash.data.Prefs) = Card { val looks = dev.obdash.render.Colors.Look.entries; val dark = dev.obdash.render.Colors.look.dark
    @Composable fun dot(c: Int, size: Int = 14) = Box(Modifier.size(size.dp).clip(CircleShape).background(Color(c)))
    Text("Theme", color = Ink); Row { looks.forEach { l -> TextButton({ core.settings.look(l.name) }) { Text(l.label, color = if (p.look == l.name) Accent else Ink2) } } }
    dev.obdash.render.Colors.Theme.entries.forEach { t -> val on = p.theme == t.name
        Row(Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton) { core.settings.theme(t.name) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(on, null); Text(t.label, color = Ink, modifier = Modifier.padding(start = 10.dp).weight(1f)); dot(t.main(dark)); Spacer(Modifier.width(6.dp)); dot(t.second(dark)) } }
    if (p.theme == "CUSTOM") for ((name, second) in listOf("Main color" to false, "RPM, throttle and bank 2" to true)) { val now = if (second) p.second else p.main; val other = if (second) p.main else p.second
        Text(name, color = Ink2, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        FlowRow { dev.obdash.render.Colors.swatches.forEachIndexed { i, c -> Box(Modifier.size(44.dp).clip(CircleShape).clickable(enabled = c != other, onClickLabel = "Color ${i + 1}") { core.settings.ownColors(if (second) p.main else c, if (second) c else p.second) }
            .border(if (c == now) 3.dp else 0.dp, if (c == now) Ink else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) { if (c != other) dot(c, 30) else dot(c, 10) } } } }
}

@Composable
fun SettingsScreen(core: Core, back: () -> Unit, scroll: ScrollState = rememberScrollState(), go: (String) -> Unit) {
    val p by core.settings.flow.collectAsStateWithLifecycle(); val demo by core.demo.collectAsStateWithLifecycle(); val info by core.engine.info.collectAsStateWithLifecycle()
    @Composable fun toggle(t: String, d: String, on: Boolean, set: (Boolean) -> Unit) = Card(Modifier.clickable { set(!on) }) { Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(t, color = Ink); Text(d, color = Ink2, fontSize = 13.sp) }; Switch(on, null) } }
    val names = listOf("Vehicle", "Recording", "Display", "Alerts", "About"); val tops = remember { mutableStateMapOf<Int, Int>() }; val scope = rememberCoroutineScope(); var picked by remember { mutableIntStateOf(4) }
    @Composable fun section(i: Int) = Text(names[i], color = Accent, fontSize = 15.sp, modifier = Modifier.semantics { heading() }.onGloballyPositioned { tops[i] = it.positionInParent().y.toInt() }.padding(start = 4.dp, top = 16.dp, bottom = 4.dp))
    Titled("Settings", back) {
        // The last sections can share the end of the page; there the one tapped counts.
        val at by remember { derivedStateOf { if (scroll.maxValue in 1..scroll.value) picked else names.indices.lastOrNull { (tops[it] ?: 0) <= scroll.value + 8 } ?: 0 } }
        Row(Modifier.horizontalScroll(rememberScrollState())) { names.forEachIndexed { i, n -> TextButton({ picked = i; scope.launch { scroll.animateScrollTo(tops[i] ?: 0) } }) { Text(n, color = if (i == at) Accent else Ink2) } } }
        Column(Modifier.verticalScroll(scroll)) {
        section(0)
        Card(Modifier.clickable { go("setup") }) { Text("Adapter", color = Ink); Text(p.adapter?.let { "${it.name}, ${it.radio.label}" + (info?.let { i -> "\n${i.id}, ${i.protocolName}" } ?: "") } ?: "None chosen", color = Ink2, fontSize = 13.sp) }
        val vs by core.vehicles.flow.collectAsStateWithLifecycle(); val cur = vs.firstOrNull { it.id == p.vehicle }
        Card(Modifier.clickable { go("vehicles") }) { Text("Vehicles", color = Ink); Text(cur?.name.orEmpty().ifEmpty { "Optional. Name yours, read its VIN, or add another." } + if (vs.size > 1) ", ${vs.size} in total" else "", color = Ink2, fontSize = 13.sp)
            vs.filter { it.openRecalls.isNotEmpty() }.forEach { v -> Text("${v.openRecalls.size} recall${if (v.openRecalls.size == 1) "" else "s"} issued for the model. Check yours" + (if (vs.size > 1) " for ${v.name.ifEmpty { "My vehicle" }}" else ""), color = Warn, fontSize = 13.sp) } }
        AdapterHealthCard(core)
        SpeedCard(core)
        section(1)
        DataLogCard(core)
        toggle("Record trips automatically", "Starts when the engine runs and stops a minute after it is off. The app has to be opened once per drive, on the phone or on Android Auto.", p.autoLog, core.settings::autoLog)
        GpsCard(core); UploadCard(core)
        section(2)
        toggle("Keep the screen on", "While a dashboard is showing", p.keepScreenOn, core.settings::keepScreenOn)
        UnitsCard(core)
        ThemeCard(core, p)
        Card { Text("Gauge style", color = Ink); Row { dev.obdash.render.GaugeStyle.entries.forEach { g -> TextButton({ core.settings.gauges(g.name) }) { Text(g.label, color = if (p.gauges == g.name) Accent else Ink2) } } } }
        section(3)
        SoundCard(core)
        section(4)
        toggle("Demo mode", "Simulated truck. Turns itself off when the app closes.", demo, core::setDemo)
        AboutCard { go("licenses") }
        Text("Only reads from the vehicle, except when you clear codes yourself. Goes online only to upload logs to an address you enter, or to look up a VIN or recalls when you tap that.", color = Ink2, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
    } }
}
