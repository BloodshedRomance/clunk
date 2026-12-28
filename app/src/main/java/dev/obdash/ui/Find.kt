package dev.obdash.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.obdash.Core
import dev.obdash.data.Vin
import dev.obdash.obd.CustomSensor
import dev.obdash.obd.Hit
import dev.obdash.obd.Link
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun left(s: Double) = when { s < 90 -> "about a minute left"; s < 5400 -> "about ${Math.round(s / 60)} min left"; else -> "about ${Math.round(s / 360) / 10.0} h left" }
private fun module(m: String) = when (m) { "" -> ""; "7E0" -> "Engine computer"; "7E1" -> "Usually the transmission"; else -> "Module $m" }

/** Looks for brand-specific codes this vehicle answers, and turns the useful ones into sensors. */
@Composable
fun FindScreen(core: Core, back: () -> Unit) {
    val st by core.finder.state.collectAsStateWithLifecycle(); val link by core.engine.link.collectAsStateWithLifecycle(); val demo by core.demo.collectAsStateWithLifecycle(); val p by core.settings.flow.collectAsStateWithLifecycle()
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val s = st.search; val on = link is Link.Connected
    var picked by remember(p.vehicle, demo) { mutableStateOf<Set<Pair<String, String>>>(emptySet()) }; val known = remember(p.custom, p.vehicle, demo, link) { core.known() }
    fun added(h: Hit) = p.custom.firstOrNull { h.same(it) }
    // Nothing on this screen needs live readings, so the search gets the adapter to itself.
    LaunchedEffect(Unit) { core.engine.show("phone", emptySet()) }
    val shown = remember(s.hits) { s.hits.sortedByDescending { it.changed } }; val chosen = s.hits.filter { (it.module to it.request) in picked && added(it) == null }
    val rate = st.perSecond.takeIf { it > 0 } ?: 10.0
    Titled("Find hidden sensors", back) { LazyColumn {
        item { Text("Oil pressure, transmission temperature and similar readings often hide behind codes only the maker knows. This tries the codes and lists the ones that answer. It only sends read requests.", color = Ink2, fontSize = 13.sp)
            Text("Park outdoors with the engine running, or the ignition on for a short session. A full search can take hours, but you can stop at any time and continue another day.", color = Ink2, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
        if (known.isNotEmpty()) item { Card { Text("CLUNK already knows ${known.size} for this ${Vin.about(core.settings.kind.orEmpty()) ?: "vehicle"}", color = Ink); Text(known.joinToString { it.name }, color = Ink2, fontSize = 13.sp)
            TextButton({ core.addCustom(known) }) { Text("Add them") } } }
        item { Card {
            if (s.started) { Text(if (s.done) "Search finished" else "%.1f%% searched".format(s.share * 100), color = Ink); LinearProgressIndicator({ s.share }, Modifier.fillMaxWidth().padding(vertical = 8.dp))
                Text(listOfNotNull("${s.hits.size} found", if (s.blocks > 0) "long replies ignored: ${s.blocks}" else null, if (st.running && !s.done && st.perSecond > 0) left((s.total - s.at) / rate) else null).joinToString(" · "), color = Ink2, fontSize = 13.sp)
            } else Text(if (st.running) "Looking for modules…" else "Not searched yet", color = Ink)
            Row { if (st.running) TextButton(core::stopSearch) { Text("Stop") } else {
                TextButton(core::startSearch, enabled = on) { Text(if (s.done) "Search again" else if (s.started) "Continue" else "Start") }
                if (s.hits.isNotEmpty()) TextButton(core::recheckSearch, enabled = on) { Text("Check for changes") } } }
            st.note?.let { Text(it, color = Warn, fontSize = 13.sp) }
            if (!on) Text("Connect to the vehicle to search.", color = Ink2, fontSize = 13.sp) } }
        if (s.hits.isNotEmpty()) item { Card {
            Text("These are raw numbers. To work out what one is, tap Check for changes after revving the engine, warming up or switching something on, and compare with the dash. Rename it under Custom sensors once you know.", color = Ink2, fontSize = 13.sp)
            Row { TextButton({ picked = s.hits.filter { it.changed }.map { it.module to it.request }.toSet() }, enabled = s.hits.any { it.changed }) { Text("Pick the changing ones") }; if (picked.isNotEmpty()) TextButton({ picked = emptySet() }) { Text("Pick none") } }
            if (chosen.isNotEmpty()) Text("With the data log on, these ${chosen.size} would use about ${Math.round(chosen.size * 10 / rate).coerceAtLeast(1)}% of the adapter's speed.", color = Ink2, fontSize = 13.sp)
            Row { TextButton({ core.addCustom(chosen.map { it.sensor(0) }); picked = emptySet() }, enabled = chosen.isNotEmpty() && !demo) { Text(if (chosen.isEmpty()) "Add" else "Add ${chosen.size}") }
                TextButton({ scope.launch { val f = withContext(Dispatchers.IO) { File(exports(c), "CLUNK-sensors-${s.kind.ifEmpty { "unknown" }}.csv").apply { writeText(CustomSensor.exportTorque(s.hits.map { h -> added(h) ?: h.sensor(0) })) } }; share(c, listOf(f), "text/csv") } }) { Text("Export") } }
            Text(if (demo) "Adding is off in demo mode." else "The export names the kind of vehicle but not its full VIN, and contains no readings.", color = Ink2, fontSize = 12.sp) } }
        items(shown, { it.module + "/" + it.request }) { h -> val key = h.module to h.request; val have = added(h)
            Row(Modifier.fillMaxWidth().clickable(enabled = have == null) { picked = if (key in picked) picked - key else picked + key }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(have != null || key in picked, null, Modifier.padding(horizontal = 10.dp), enabled = have == null)
                Column(Modifier.weight(1f)) { Text(have?.name ?: h.label, color = Ink); Text(listOf(module(h.module), if (have != null) "Added" else if (h.changed) "Changes" else "Same so far").filter { it.isNotEmpty() }.joinToString(" · "), color = Ink2, fontSize = 12.sp) }
                Text(h.value.toString(), color = if (h.changed) Ink else Ink2) } }
    } }
}
