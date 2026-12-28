package dev.obdash.ui

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.obdash.Core
import dev.obdash.data.Export
import dev.obdash.data.Widget
import dev.obdash.obd.Sensors
import dev.obdash.render.Block
import dev.obdash.render.Report
import dev.obdash.render.ReportData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

suspend fun loadReport(core: Core, id: Long): ReportData? = withContext(Dispatchers.IO) {
    val s = core.dao.session(id) ?: return@withContext null; val ev = core.dao.events(id)
    val m = core.dao.sensors(id).associate { it.sensor to core.dao.series(id, it.sensor).map { r -> r.t to r.value } }
    ReportData(s, m, ev, SavedSource(m, ev.filter { it.kind == "disconnect" }.map { it.t }), maxOf(1000, m.values.maxOfOrNull { it.last().first } ?: 0))
}

@Composable
fun ReportScreen(core: Core, id: Long, back: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); var data by remember { mutableStateOf<ReportData?>(null) }; var gone by remember { mutableStateOf(false) }
    LaunchedEffect(id) { data = loadReport(core, id); gone = data == null }
    val d = data; val all = remember(d) { d?.let { x -> replayCharts(x.series.filterValues { it.isNotEmpty() }.keys.filter { !it.startsWith("gps.l") }.toSet()) }.orEmpty() }
    var off by remember { mutableStateOf<Set<Long>>(emptySet()) }; var picking by remember { mutableStateOf(false) }; var x by remember { mutableStateOf("010C") }; var y by remember { mutableStateOf("calc.trim1") }; var busy by remember { mutableStateOf(false) }
    // Something that never changed is one number, and the summary already has it.
    LaunchedEffect(d) { if (d != null) off = all.filter { w -> w.sensors.all { k -> d.series[k].orEmpty().map { it.second }.distinct().size < 2 } }.map { it.id }.toSet() }
    LaunchedEffect(d) { d?.series?.keys?.let { k -> if (x !in k) x = k.firstOrNull() ?: x; if (y !in k) y = k.lastOrNull() ?: y } }
    Titled(if (d?.session?.demo == true) "Report · DEMO DATA" else "Report", back, wide = true) {
        if (d == null) { if (gone) Text("That recording is gone.", color = Ink2) else LinearProgressIndicator(Modifier.fillMaxWidth()); return@Titled }
        val blocks = remember(d, off, x, y) { Report.blocks(d, all.filter { it.id !in off }, x to y) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button({ busy = true; scope.launch { try { val f = withContext(Dispatchers.IO) { File(exports(c), Export.fileName(d.session, "pdf")).also { f -> f.outputStream().use { Report.pdf(if (d.session.demo) "CLUNK report, DEMO DATA" else "CLUNK report", blocks, it) } } }; share(c, listOf(f), "application/pdf") } finally { busy = false } } }, enabled = !busy) { Text(if (busy) "Making PDF" else "Share PDF") }
            TextButton({ picking = !picking }) { Text(if (picking) "Hide choices" else "Choose graphs") }
        }
        if (picking) {
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) { all.forEach { w -> FilterChip(w.id !in off, { off = if (w.id in off) off - w.id else off + w.id }, { Text(name(w)) }) } }
            Row(verticalAlignment = Alignment.CenterVertically) { Pick("Up", y, d.series.keys) { y = it }; Text("against", color = Ink2); Pick("Across", x, d.series.keys) { x = it } }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) { items(blocks) { b -> Column { if (b.title.isNotEmpty()) Text(b.title, color = Ink, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)); View(b) } } }
    }
}

private fun name(w: Widget) = w.title ?: w.sensors.joinToString { Sensors.catalog()[it]?.short ?: it }

@Composable private fun Pick(what: String, now: String, keys: Set<String>, set: (String) -> Unit) { var open by remember { mutableStateOf(false) }; val cat = Sensors.catalog()
    Box { TextButton({ open = true }) { Text("$what: ${cat[now]?.short ?: now}") }; DropdownMenu(open, { open = false }) { keys.mapNotNull { cat[it] }.sortedBy { it.name }.forEach { s -> DropdownMenuItem({ Text(s.name) }, { open = false; set(s.key) }) } } } }

/** The page's own drawing, laid out for the width of this screen. */
@Composable private fun View(b: Block) = Canvas(Modifier.fillMaxWidth().height(b.height.dp)) {
    drawIntoCanvas { val n = it.nativeCanvas; n.save(); n.scale(density, density); b.draw(n, RectF(0f, 0f, size.width / density, b.height)); n.restore() }
}
