package dev.obdash.ui

import android.Manifest
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.obdash.Core
import dev.obdash.data.DataLog
import dev.obdash.data.DownloadsSink
import dev.obdash.data.Upload
import dev.obdash.obd.CustomSensor
import dev.obdash.obd.PerformanceTimer
import dev.obdash.obd.PollSpeed
import dev.obdash.obd.Units
import dev.obdash.service.Gps
import dev.obdash.service.Tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun sec(v: Double?) = v?.let { "%.2f s".format(it) } ?: "—"

@Composable
fun PerformanceScreen(core: Core, back: () -> Unit) {
    val now by ticker(core, 100); val runs by core.dao.runs().collectAsStateWithLifecycle(emptyList()); val t = core.timer; val info by core.engine.info.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { core.timing = true; onDispose { core.timing = false } }
    LaunchedEffect(Unit) { core.engine.show("phone", setOf("010D")) }
    val v = now.let { core.engine.live.series("010D")?.lastValue() }?.takeIf { now - it.first < 3000 }
    Titled("Acceleration timing", back) { Column(Modifier.verticalScroll(rememberScrollState())) {
        Card { Text(v?.let { Units.format(it.second * 0.621371, 0) + " mph" } ?: "No speed yet", color = Ink, fontSize = 40.sp)
            Text(when { v == null -> "Waiting for the vehicle's speed"; t.state == PerformanceTimer.State.READY -> "Ready. The clock starts when you move."
                t.state == PerformanceTimer.State.RUNNING -> "Running: %.1f s".format(t.elapsed); else -> "Come to a full stop to get ready" }, color = Ink2)
            t.run.takeIf { it.any }?.let { Text("0–60 mph ${sec(it.zeroTo60)} · 1/8 mile ${sec(it.eighth)}", color = Ink, modifier = Modifier.padding(top = 6.dp)) } }
        Text("Uses the vehicle's own speed signal, so expect about a tenth or two of error. Closed course only.", color = Ink2, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
        if (info != null && info!!.supported.none { it == 0x62 }) Text("This vehicle does not report engine torque, so horsepower is not shown.", color = Ink2, fontSize = 13.sp)
        runs.forEach { r -> Card { Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) {
            Text(date(r.at) + if (r.demo) " · DEMO" else "", color = Ink2, fontSize = 13.sp); Text("0–60 mph  ${sec(r.zeroTo60)}", color = Ink)
            Text("1/8 mile  ${sec(r.eighth)}" + (r.eighthMph?.let { " at %.0f mph".format(it) } ?: ""), color = Ink); Text("1/4 mile  ${sec(r.quarter)}" + (r.quarterMph?.let { " at %.0f mph".format(it) } ?: ""), color = Ink) }
            TextButton({ core.launch { core.dao.deleteRun(r.id) } }) { Text("Delete", color = Ink2) } } } }
    } }
}

@Composable
fun CustomScreen(core: Core, find: () -> Unit, back: () -> Unit) {
    val p by core.settings.flow.collectAsStateWithLifecycle(); var edit by remember { mutableStateOf<CustomSensor?>(null) }; var note by remember { mutableStateOf<String?>(null) }
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val next = (p.custom.maxOfOrNull { it.id } ?: 0) + 1; val now by ticker(core, 500)
    LaunchedEffect(p.custom) { core.engine.show("phone", p.custom.map { it.key }.toSet()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? -> if (u != null) scope.launch {
        val t = withContext(Dispatchers.IO) { runCatching { c.contentResolver.openInputStream(u)!!.bufferedReader().use { r -> val b = CharArray(1_000_000); var n = 0; while (n < b.size) { val k = r.read(b, n, b.size - n); if (k < 0) break; n += k }; String(b, 0, n) } }.getOrNull() }
        if (t == null) { note = "That file could not be read."; return@launch }
        val (ok, bad) = CustomSensor.importTorque(t, next); val new = ok.filter { n -> p.custom.none { it.request == n.request && it.formula == n.formula && it.name == n.name } }
        core.settings.custom(p.custom + new); note = "Added ${new.size}." + (if (bad.isNotEmpty()) " Skipped ${bad.size}: ${bad.take(3).joinToString("; ")}" else "") } }
    edit?.let { CustomEditor(it, { edit = null }) { s -> core.settings.custom(p.custom.filter { it.id != s.id } + s); edit = null }; return }
    Titled("Custom sensors", back) { Column(Modifier.verticalScroll(rememberScrollState())) {
        Text("Brand-specific readings beyond the standard ones. Type them in, or import a Torque sensor list (CSV). Read requests only.", color = Ink2)
        Row { TextButton({ edit = CustomSensor(next, "", "", "", "") }) { Text("Add") }; TextButton({ pick.launch(arrayOf("*/*")) }) { Text("Import list") }; TextButton(find) { Text("Find hidden sensors") } }
        note?.let { Text(it, color = Ink) }
        p.custom.forEach { s -> val last = now.let { core.engine.live.series(s.key)?.lastValue() }
            Card(Modifier.clickable { edit = s }) { Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(s.name, color = Ink); Text("${s.request}  ${s.formula}", color = Ink2, fontSize = 12.sp) }
                Text(last?.let { Units.format(it.second, 2) + " " + s.unit } ?: "No reading", color = Ink2, fontSize = 13.sp); TextButton({ core.settings.custom(p.custom.filter { it.id != s.id }) }) { Text("Delete", color = Ink2) } } } }
    } }
}

@Composable
private fun CustomEditor(s: CustomSensor, back: () -> Unit, save: (CustomSensor) -> Unit) {
    var name by remember { mutableStateOf(s.name) }; var short by remember { mutableStateOf(s.short) }; var req by remember { mutableStateOf(s.request) }; var f by remember { mutableStateOf(s.formula) }
    var unit by remember { mutableStateOf(s.unit) }; var lo by remember { mutableStateOf(Units.format(s.min, 0)) }; var hi by remember { mutableStateOf(Units.format(s.max, 0)) }; var mod by remember { mutableStateOf(s.module) }
    val made = s.copy(name = name.trim(), short = short.trim(), request = req.trim().uppercase().replace(" ", ""), formula = f, unit = unit.trim(), min = lo.toDoubleOrNull() ?: 0.0, max = hi.toDoubleOrNull() ?: -1.0, module = mod.trim().uppercase())
    @Composable fun field(l: String, v: String, num: Boolean = false, set: (String) -> Unit) = OutlinedTextField(v, set, Modifier.fillMaxWidth().padding(vertical = 3.dp), label = { Text(l) }, singleLine = true, keyboardOptions = if (num) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default)
    androidx.activity.compose.BackHandler { back() }
    Titled(if (s.name.isEmpty()) "New sensor" else "Edit sensor", back) { Column(Modifier.verticalScroll(rememberScrollState())) {
        field("Name", name) { name = it }; field("Short name", short) { short = it }; field("Request, like 221234", req) { req = it }
        field("Formula, like (A*256+B)/10-40", f) { f = it }; field("Unit", unit) { unit = it }; field("Range from", lo, true) { lo = it }; field("Range to", hi, true) { hi = it }
        field("Module address, usually blank", mod) { mod = it }
        val why = made.problem(); if (why != null) Text(why, color = Warn, modifier = Modifier.padding(vertical = 4.dp))
        Button({ save(made) }, enabled = why == null) { Text("Save") }
    } }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun UnitsCard(core: Core) {
    val p by core.settings.flow.collectAsStateWithLifecycle()
    Card { Text("Units", color = Ink); Text("For dashboards, graphs and reports. A dashboard tile can still use its own. CSV files name the unit on every row and do not change.", color = Ink2, fontSize = 13.sp)
        Units.choices.forEach { c -> val now = p.units[c.key]?.takeIf { it in c.units } ?: c.units[0]
            Row(verticalAlignment = Alignment.CenterVertically) { Text(c.name, color = Ink, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { c.units.forEach { u -> FilterChip(u == now, { core.settings.unit(c.key, u) }, { Text(u) }) } } } } }
}

/** Off, 1, 5 or 10 minutes, and what it has produced. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataLogCard(core: Core) {
    val p by core.settings.flow.collectAsStateWithLifecycle(); val files by core.dao.logFiles().collectAsStateWithLifecycle(emptyList()); val bad by core.dataLog.problem.collectAsStateWithLifecycle()
    Card { Text("Data log", color = Ink); Text("Records the standard OBD2 sensors CLUNK can read from this vehicle, plus any custom or hidden ones you have added. A vehicle may have more that it does not share this way. Each file holds the readings from the past " + (if (p.dataLog > 0) "${p.dataLog} minute" + (if (p.dataLog > 1) "s" else "") else "1, 5 or 10 minutes") + ".", color = Ink2, fontSize = 13.sp)
        val opts = listOf(0 to "Off", 1 to "1 min", 5 to "5 min", 10 to "10 min")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 8.dp)) { opts.forEachIndexed { i, (n, t) -> SegmentedButton(p.dataLog == n, { core.setDataLog(n) }, SegmentedButtonDefaults.itemShape(i, opts.size), icon = {}) { Text(t) } } }
        Text(if (p.dataLog > 0) "Starts when the engine runs, or when you tap Record. Files go to Download/CLUNK." else "Files go to Download/CLUNK on this device.", color = Ink2, fontSize = 13.sp)
        Text("Keeps the newest ${DataLog.KEEP} files and deletes older ones." + (if (p.uploadUrl.isNotEmpty()) " Files not uploaded yet are kept longer." else "") + " Full trips stay under Recordings.", color = Ink2, fontSize = 13.sp)
        files.firstOrNull()?.let { Text("Latest: ${it.name}, ${maxOf(1, it.bytes / 1024)} KB", color = Ink2, fontSize = 13.sp) }
        bad?.let { Text("$it. Trying again.", color = Warn, fontSize = 13.sp) }
        val c = LocalContext.current; var note by remember { mutableStateOf<String?>(null) }
        OutlinedButton({ note = openLogFolder(c) }, Modifier.padding(top = 8.dp)) { Text("Open folder") }
        note?.let { Text(it, color = Warn, fontSize = 13.sp) } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoundCard(core: Core) {
    val c = LocalContext.current; val p by core.settings.flow.collectAsStateWithLifecycle(); val scope = rememberCoroutineScope(); var note by remember { mutableStateOf<String?>(null) }
    fun play() { scope.launch { note = if (core.warnSound()) null else "The phone could not play that sound, so two beeps are used instead." } }
    @Suppress("DEPRECATION") val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)?.let { core.settings.warnSound(it.toString()); play() } }
    val own = Tone.entries.none { it.name == p.warnSound }
    val name = remember(p.warnSound) { if (own) runCatching { RingtoneManager.getRingtone(c, Uri.parse(p.warnSound))?.getTitle(c) }.getOrNull() ?: "Phone sound" else null }
    Card { Row(Modifier.clickable { core.settings.sound(!p.sound) }, verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("Sound for warnings", color = Ink); Text("Plays when a reading passes a warning you set, on any dashboard", color = Ink2, fontSize = 13.sp) }; Switch(p.sound, null) }
        if (p.sound) {
            var v by remember(p.warnVolume) { mutableFloatStateOf(p.warnVolume.toFloat()) }
            Text("Volume ${v.toInt()}%" + if (v < 1) ", silent" else "", color = Ink2, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            Slider(v, { v = it }, Modifier.semantics { contentDescription = "Warning volume" }, valueRange = 0f..100f, onValueChangeFinished = { core.settings.warnVolume(v.toInt()); play() })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Tone.entries.forEach { t -> FilterChip(p.warnSound == t.name, { core.settings.warnSound(t.name); play() }, { Text(t.label) }) }
                FilterChip(own, { try { pick.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER).putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL).putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false).putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, if (own) Uri.parse(p.warnSound) else null)) } catch (e: ActivityNotFoundException) { note = "This phone has no sound picker." } }, { Text(name ?: "Phone sounds…") })
            }
            note?.let { Text(it, color = Warn, fontSize = 13.sp) }
        } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedCard(core: Core) {
    val p by core.settings.flow.collectAsStateWithLifecycle(); val tune by core.engine.tune.collectAsStateWithLifecycle(); val top = dev.obdash.obd.Tuner().top(p.batchCap)
    Card { Text("Polling speed", color = Ink); Text(if (p.speed == PollSpeed.AUTO) "Starts easy, speeds up while the adapter keeps up, and backs off at the first trouble. Now at step ${minOf(tune.level, top) + 1} of ${top + 1}." else "Fixed. After two quick drops in a row the app slows down by itself.", color = Ink2, fontSize = 13.sp)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) { PollSpeed.entries.forEachIndexed { i, s -> SegmentedButton(p.speed == s, { core.settings.speed(s) }, SegmentedButtonDefaults.itemShape(i, PollSpeed.entries.size), icon = {}) { Text(s.label) } } } }
}

/** Tells a bad adapter from a bad app. */
@Composable
fun AdapterHealthCard(core: Core) {
    val s by core.engine.stats.collectAsStateWithLifecycle(); val v = s.verdict; val bad = v != dev.obdash.obd.AdapterStats.Verdict.GOOD && v != dev.obdash.obd.AdapterStats.Verdict.UNKNOWN
    Card { Text("Adapter health", color = Ink); Text(v.text, color = if (bad) Warn else Ink2, fontSize = 13.sp); Text(s.counts, color = Ink2, fontSize = 13.sp)
        if (s.requests > 0) TextButton({ core.startOver() }) { Text("Start over") } }
}

/** Shows Download/CLUNK in the phone's file app. Returns why not, or null. */
private fun openLogFolder(c: Context): String? {
    @Suppress("DEPRECATION") val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DownloadsSink.FOLDER)
    if (!dir.isDirectory) return "No log files yet. The folder appears with the first one."
    val at = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:${Environment.DIRECTORY_DOWNLOADS}/${DownloadsSink.FOLDER}")
    for (i in listOf(Intent(Intent.ACTION_VIEW).setDataAndType(at, DocumentsContract.Document.MIME_TYPE_DIR), Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)))
        try { c.startActivity(i); return null } catch (e: ActivityNotFoundException) { } catch (e: SecurityException) { }
    return "No file app could open it. Look in Download/CLUNK."
}

@Composable
fun GpsCard(core: Core) {
    val c = LocalContext.current; val p by core.settings.flow.collectAsStateWithLifecycle(); var refused by remember { mutableStateOf(false) }; var telling by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (Gps.allowed(c)) core.setGps(true) else refused = true }
    Card(Modifier.clickable { if (p.gps) core.setGps(false) else telling = true }) { Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text("GPS speed and track", color = Ink); Text("Adds where you drove to recordings and to any file you share or upload. Works in the background while connected to the vehicle.", color = Ink2, fontSize = 13.sp)
            if (refused) Text("Android needs the precise location permission for this.", color = Warn, fontSize = 13.sp) }; Switch(p.gps, null) } }
    // Said before Android asks, and nothing is read until the person agrees.
    if (telling) AlertDialog({ telling = false }, { TextButton({ telling = false; if (Gps.allowed(c)) core.setGps(true) else ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) { Text("Turn on") } },
        dismissButton = { TextButton({ telling = false }) { Text("Not now") } }, title = { Text("Record your location?") }, text = { Text(GPS_NOTICE) })
}

const val GPS_NOTICE = "CLUNK collects your location to show GPS speed and to record where you drove, even when the app is closed or not in use, for as long as it is connected to your vehicle.\n\n" +
    "It is saved on this device in recordings and log files. It leaves the device only in files you share, or in log files if you have set up uploading.\n\nYou can turn this off here at any time."

@Composable
fun UploadCard(core: Core) {
    val c = LocalContext.current; val p by core.settings.flow.collectAsStateWithLifecycle(); var url by remember { mutableStateOf(p.uploadUrl) }; var open by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { core.upload() }
    Card(Modifier.clickable { open = !open }) { Text("Upload log files", color = Ink); Text(if (p.uploadUrl.isEmpty()) "Off. Nothing leaves this device." else "To ${p.uploadUrl}" + if (p.uploadNote.isEmpty()) "" else "\n${p.uploadNote}", color = Ink2, fontSize = 13.sp)
        if (open) { OutlinedTextField(url, { url = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Your server's address") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            val why = if (url.isEmpty()) null else Upload.problem(url); why?.let { Text(it, color = Warn, fontSize = 13.sp) }
            Row(Modifier.clickable { core.settings.upload(p.uploadUrl, !p.uploadWifi) }, verticalAlignment = Alignment.CenterVertically) { Checkbox(p.uploadWifi, null, Modifier.padding(8.dp)); Text("Wi-Fi only", color = Ink) }
            Row { Button({ core.settings.upload(url, p.uploadWifi); open = false; if (url.isEmpty()) Upload.cancel(c) else if (android.os.Build.VERSION.SDK_INT >= 37) ask.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) else core.upload() }, enabled = why == null) { Text(if (url.isEmpty()) "Turn off" else "Save") }
                if (p.uploadUrl.isNotEmpty()) TextButton({ core.upload() }) { Text("Send now") } } } }
}
