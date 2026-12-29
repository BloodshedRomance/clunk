package dev.obdash.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.obdash.Core
import dev.obdash.data.*
import dev.obdash.obd.Link
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NameDialog(title: String, start: String, label: String, close: () -> Unit, save: (String) -> Unit) {
    var t by remember { mutableStateOf(start) }
    AlertDialog(close, { TextButton({ save(t.trim()); close() }) { Text("Save") } }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text(title) },
        text = { OutlinedTextField(t, { t = it.take(40) }, singleLine = true, label = { Text(label) }) })
}

/** Everything here is optional. The app works the same if nobody ever opens it. */
@Composable
fun VehiclesScreen(core: Core, back: () -> Unit) {
    val p by core.settings.flow.collectAsStateWithLifecycle(); val list by core.vehicles.flow.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<Vehicle?>(null) }; var adding by remember { mutableStateOf(false) }; var sure by remember { mutableStateOf<Long?>(null) }
    val scroll = rememberScrollState(); val scope = rememberCoroutineScope(); var recallsAt by remember { mutableIntStateOf(0) }
    Titled("Vehicles", back) { Column(Modifier.verticalScroll(scroll)) {
        Text("Optional. Each vehicle keeps its own dashboards, adapter and custom sensors.", color = Ink2, fontSize = 13.sp)
        for (v in list) { val on = v.id == p.vehicle
            Card(Modifier.clickable(enabled = !on) { core.launch { core.switchVehicle(v.id) } }) {
                Text(v.title.ifEmpty { "My vehicle" }, color = if (on) Accent else Ink, fontSize = 16.sp)
                if (v.temporary) Text("Temporary. Forgotten when you use another vehicle or CLUNK restarts.", color = Warn, fontSize = 13.sp)
                Text(listOfNotNull(if (on && list.size > 1) "In use now" else if (!on) "Tap to use" else null, v.details).joinToString(" · ").ifEmpty { "No details yet" }, color = Ink2, fontSize = 13.sp)
                val n = v.openRecalls.size; if (n > 0) Row(Modifier.clickable(enabled = on) { scope.launch { scroll.animateScrollTo(recallsAt) } }.padding(vertical = 8.dp)) {
                    Text("⚠ " + issued(n), color = Warn, modifier = Modifier.weight(1f)); if (on) Text("Check", color = Accent) }
                Row { if (v.temporary) TextButton({ core.keepVehicle(v.id) }) { Text("Keep it") }; TextButton({ renaming = v }) { Text("Rename") }
                    if (list.any { it.id != v.id && !it.temporary }) TextButton({ if (sure == v.id) { sure = null; core.launch { core.deleteVehicle(v.id) } } else sure = v.id }) { Text(if (sure == v.id) "Tap again to delete it and its dashboards" else "Delete", color = if (sure == v.id) Color(0xFFEB6263) else Ink2) } }
            } }
        TextButton({ adding = true }) { Text("Add a vehicle") }
        list.firstOrNull { it.id == p.vehicle }?.let { v -> key(v.id) { VinCard(core, v) { scope.launch { scroll.animateScrollTo(recallsAt) } }
            Box(Modifier.onGloballyPositioned { recallsAt = it.positionInParent().y.toInt() }) { if (p.recalls || v.recalls != null) RecallCard(core, v, p.recalls) } } }
        if (list.size > 1) Card(Modifier.clickable { core.settings.byVin(!p.byVin) }) { Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("Recognize my vehicle by VIN", color = Ink)
            Text("After connecting, switches to the vehicle with the same saved VIN.", color = Ink2, fontSize = 13.sp) }; Switch(p.byVin, null) } }
    } }
    renaming?.let { v -> NameDialog("Rename vehicle", v.name, "Name", { renaming = null }) { core.vehicles.update(v.id) { o -> o.copy(name = it) } } }
    if (adding) NameDialog("Add a vehicle", "", "Name", { adding = false }) { core.launch { core.addVehicle(it) } }
}

private fun issued(n: Int) = "$n recall${if (n == 1) " was" else "s were"} issued for this model"

/** Recalls stay here until the VIN is checked or each one is dealt with. */
@Composable
private fun RecallCard(core: Core, v: Vehicle, on: Boolean) {
    val m = v.model ?: return; val c = LocalContext.current; val scope = rememberCoroutineScope(); var busy by remember { mutableStateOf(false) }; var note by remember { mutableStateOf<String?>(null) }; var open by remember { mutableStateOf<String?>(null) }; var all by remember { mutableStateOf(false) }
    val left = v.openRecalls; val done = v.recalls.orEmpty().size - left.size; var list by remember { mutableStateOf(false) }
    Card { Text(if (v.checked == 0L) "Recalls not checked yet" else if (v.recalls == null) "No recall list found" else if (left.isNotEmpty()) issued(left.size) else if (v.clear > 0) "No open recalls" else if (done > 0) "No recalls left to check" else "No recalls listed for this model", color = if (left.isEmpty()) Ink else Warn)
        Text(if (v.checked == 0L) "Refresh asks NHTSA what it lists for the ${m.year} ${m.make} ${m.names[0]}. It can take up to a minute." else if (v.recalls == null) "NHTSA has no list under this model name. That does not mean there are none, so check your VIN on its site."
            else if (left.isNotEmpty()) "That is every ${m.year} ${m.make} ${m.names[0]}, not only yours. Yours may not be affected or may already be repaired."
            else if (v.clear > 0) "You checked your VIN on ${java.text.DateFormat.getDateInstance().format(java.util.Date(v.clear))}. Refresh looks for new ones." else "Your VIN is the surest way to check.", color = Ink2, fontSize = 13.sp)
        if (left.any { it.doNotDrive }) Text("NHTSA says not to drive some of them until repaired, so check yours.", color = Color(0xFFEB6263), modifier = Modifier.padding(top = 6.dp))
        FlowRow { OutlinedButton({ try { c.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Recalls.page(v.vin)))) } catch (e: android.content.ActivityNotFoundException) { note = "Open nhtsa.gov/recalls in a browser." } }) { Text("Check my VIN") }
            if (left.isNotEmpty()) TextButton({ core.vehicles.update(v.id) { it.cleared(System.currentTimeMillis()) }; list = false }) { Text("It says 0") }
            if (on) TextButton({ busy = true; note = null; scope.launch { try { core.checkRecalls(v.id, m) } catch (e: java.io.IOException) { note = "Recalls could not be checked: ${e.message ?: "no answer"}" } finally { busy = false } } }, enabled = !busy) { Text("Refresh") } }
        Text("Opens NHTSA's site in your browser with your VIN. The app may not read the answer there" + (if (left.isNotEmpty()) ", so tap \"It says 0\" if none are open" else "") + ". The site uses Google analytics and ads, which can see the VIN.", color = Ink2, fontSize = 13.sp)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)); note?.let { Text(it, color = Warn, fontSize = 13.sp) }
        if (left.isNotEmpty()) TextButton({ list = !list }) { Text(if (list) "Hide the list" else "Show the list") }
        for (r in if (all) v.recalls.orEmpty() else if (list) left else emptyList()) { val settled = r.campaign in v.settled
            HorizontalDivider(Modifier.padding(vertical = 6.dp)); Column(Modifier.fillMaxWidth().clickable { open = if (open == r.campaign) null else r.campaign }) {
                if (r.doNotDrive || r.parkOutside) Text(listOfNotNull(if (r.doNotDrive) "Do not drive until repaired" else null, if (r.parkOutside) "Park outside until repaired" else null).joinToString(". "), color = if (settled) Ink2 else Color(0xFFEB6263), fontSize = 13.sp)
                Text(r.part.lowercase().replace(":", ", ").replaceFirstChar { it.uppercase() }, color = if (settled) Ink2 else Ink); Text(listOf(r.campaign, r.date).filter { it.isNotEmpty() }.joinToString(" · "), color = Ink2, fontSize = 12.sp)
                if (open == r.campaign) { Text(r.problem, color = Ink2, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)); Text(r.remedy, color = Ink2, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) } }
            TextButton({ core.vehicles.update(v.id) { it.copy(settled = if (settled) it.settled - r.campaign else it.settled + r.campaign) } }) { Text(if (settled) "Put back" else "Repaired or not mine") } }
        if (done > 0) TextButton({ all = !all }) { Text(if (all) "Hide the $done settled" else "Show the $done settled") } }
}

/** Nothing is saved until one of these is chosen. */
@Composable
private fun VinDialog(core: Core, f: Core.VinFound, v: Vehicle, close: () -> Unit) {
    AlertDialog(close, { Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (f.saved != null) TextButton({ close(); core.launch { core.saveVin(f) } }) { Text("Yes, use ${f.saved.title.ifEmpty { "it" }}") } else {
            TextButton({ close(); core.launch { core.saveVin(f) } }) { Text("Yes, save it") }
            TextButton({ close(); core.launch { core.borrowVehicle(f) } }) { Text("Yes, use it temporarily") } }
        TextButton(close) { Text("No, wrong vehicle", color = Ink2) } } },
        title = { Text("Is this the right vehicle?") }, text = { Column {
            Text(f.saved?.title?.ifEmpty { null } ?: Vin.summary(f.vin) ?: "Year and maker unknown", color = Ink, fontSize = 18.sp); Text(f.vin, color = Ink2)
            Spacer(Modifier.height(10.dp))
            Text(if (f.saved != null) "You already saved this vehicle." else (if (f.fresh) "Save adds it as a new vehicle, because ${v.title.ifEmpty { "this one" }} has a different VIN." else "Save puts the VIN on ${v.title.ifEmpty { "the vehicle in use" }}.") +
                " Temporary gives it its own dashboards, and forgets it when you use another vehicle or CLUNK restarts.", color = Ink2, fontSize = 13.sp) } })
}

@Composable
private fun VinCard(core: Core, v: Vehicle, showRecalls: () -> Unit) {
    val link by core.engine.link.collectAsStateWithLifecycle(); val demo by core.demo.collectAsStateWithLifecycle(); val scope = rememberCoroutineScope()
    val p by core.settings.flow.collectAsStateWithLifecycle()
    var text by remember(v.vin) { mutableStateOf(v.vin) }; var note by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; var found by remember { mutableStateOf<String?>(null) }; var checking by remember { mutableStateOf(false) }; var ask by remember { mutableStateOf<Core.VinFound?>(null) }
    fun save(vin: String) { core.vehicles.update(v.id) { it.withVin(vin) } }
    fun work(what: String, f: suspend () -> Unit) { busy = true; note = null; scope.launch { try { f() } catch (e: CancellationException) { throw e } catch (e: Exception) { note = "$what: ${e.message ?: "no answer"}" } finally { busy = false } } }
    ask?.let { f -> VinDialog(core, f, v) { ask = null } }
    Card { Text("VIN", color = Ink); Text("Stays on this device. It is never put in recordings, log files or uploads.", color = Ink2, fontSize = 13.sp)
        OutlinedTextField(text, { text = Vin.clean(it).take(17); found = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Read it or type it") })
        val why = if (text.isEmpty()) null else Vin.problem(text)
        Text(why ?: Vin.summary(text) ?: if (text.isEmpty()) "Older vehicles may not report one." else "Looks valid.", color = if (why != null) Warn else Ink2, fontSize = 13.sp)
        Row {
            TextButton({ work("Could not read it") { val s = core.engine.readVin(); if (s == null) note = "This vehicle did not report a VIN. You can type it in instead." else if (Vin.problem(s) != null) text = s else { ask = core.vinFound(s); if (ask == null) { text = s; note = "This is the VIN saved for this vehicle." } } } }, enabled = !busy && !demo && link is Link.Connected) { Text("Read VIN") }
            if (text != v.vin) TextButton({ save(text) }, enabled = why == null) { Text(if (text.isEmpty()) "Forget it" else "Save") }
        }
        if (demo) Text("Not available in demo mode.", color = Ink2, fontSize = 13.sp) else if (link !is Link.Connected) Text("Connect to the vehicle to read it.", color = Ink2, fontSize = 13.sp)
        if (text.isNotEmpty() && why == null) {
            Row(Modifier.fillMaxWidth().toggleable(p.recalls, role = Role.Checkbox) { core.settings.recalls(it) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { Checkbox(p.recalls, null); Column(Modifier.padding(start = 10.dp)) {
                Text("Also check for safety recalls", color = Ink); Text("Sends only the make, model and year to NHTSA, not the VIN.", color = Ink2, fontSize = 13.sp) } }
            OutlinedButton({ val vin = text; work("Lookup failed") { val r = withContext(Dispatchers.IO) { VinLookup.read(vin, VinLookup.fetch(vin)) }
                if (r == null) note = "The service does not know this VIN." else { core.vehicles.update(v.id) { it.withVin(vin).copy(details = listOfNotNull(r.name, r.details).joinToString(", "), model = r.model) }; found = r.name
                    if (core.settings.now.recalls) r.model?.let { m -> checking = true; try { core.checkRecalls(v.id, m) } catch (e: java.io.IOException) { note = "Recalls could not be checked: ${e.message ?: "no answer"}" } finally { checking = false } } } } }, enabled = !busy) { Text("Look up details") }
            Text("Sends the VIN to NHTSA, the US government's free service, to find the model and engine.", color = Ink2, fontSize = 13.sp)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)); if (checking) Text("Checking for recalls. This can take up to a minute.", color = Ink2, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        found?.let { n -> Text(n, color = Ink, modifier = Modifier.padding(top = 8.dp))
            // The list is below the edge of the screen, so say here that there is one.
            val left = v.openRecalls.size
            if (left > 0) Text(issued(left) + ". Scroll down to check yours.", color = Color(0xFFEB6263), modifier = Modifier.fillMaxWidth().clickable { showRecalls() }.padding(vertical = 6.dp))
            else if (v.checked > 0 && !checking) Text(if (v.recalls == null) "NHTSA has no recall list under this model name." else if (v.recalls.isEmpty()) "No recalls listed for this model." else "No recalls left to check.", color = Ink2, fontSize = 13.sp)
            if (n != v.name) TextButton({ core.vehicles.update(v.id) { it.copy(name = n.take(40)) } }) { Text("Use as the name") }
            Presets.suggest(n)?.let { s -> TextButton({ core.launch { core.addDashboard(s) }; found = null; note = "Added the ${s.label} dashboard." }) { Text("Add the ${s.label} dashboard") } } }
        note?.let { Text(it, color = Warn, fontSize = 13.sp) } }
}
