package dev.obdash.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.obdash.Core
import dev.obdash.data.Kind
import dev.obdash.data.Widget
import dev.obdash.obd.Sensor
import dev.obdash.obd.Units
import dev.obdash.render.Colors

/** Text in the shown unit <-> value in the sensor's unit. Blank means "use the default". */
internal fun parseLimit(t: String, s: Sensor, unit: String): Result<Double?> =
    if (t.isBlank()) Result.success(null) else t.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }?.let { Result.success(Units.back(it, s.unit, unit)) } ?: Result.failure(NumberFormatException())

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WidgetEditor(core: Core, start: Widget, isNew: Boolean, close: () -> Unit, save: (Widget) -> Unit) {
    val info by core.engine.info.collectAsStateWithLifecycle(); val cat = core.catalog(); val supported = info?.supported
    var kind by remember { mutableStateOf(start.kind) }; var sensors by remember { mutableStateOf(start.sensors) }; var title by remember { mutableStateOf(start.title ?: "") }
    val s = cat[sensors.firstOrNull()] ?: cat.getValue("010C")
    var unit by remember { mutableStateOf(start.shown(s)) }; var color by remember { mutableStateOf(start.color) }; var seconds by remember { mutableIntStateOf(start.seconds) }
    fun show(v: Double?) = v?.let { Units.format(Units.convert(it, s.unit, unit), 2).trimEnd('0').trimEnd('.') } ?: ""
    val f = remember { listOf(start.min, start.max, start.warnLow, start.warnHigh).map { mutableStateOf(show(it)) } }
    var dec by remember { mutableStateOf(start.decimals) }; var problem by remember { mutableStateOf<String?>(null) }; var picking by remember { mutableStateOf(isNew) }

    var double by remember { mutableStateOf(start.kind == Kind.GAUGE && start.sensors.size > 1) }

    fun pick(k: String) {
        val n = cat.getValue(k)
        sensors = if (kind == Kind.GAUGE && double) { if (k in sensors) (sensors - k).ifEmpty { listOf(k) } else sensors.take(1) + k } else if (kind == Kind.TABLE && !isNewFirst(sensors, start, isNew)) { if (k in sensors) (sensors - k).ifEmpty { listOf(k) } else if (sensors.size < MOST) sensors + k else sensors } else if (kind == Kind.CHART && !isNewFirst(sensors, start, isNew)) { if (k in sensors) (sensors - k).ifEmpty { listOf(k) } else if (sensors.size < 3 && (sensors.mapNotNull { cat[it]?.unit } + n.unit).distinct().size <= 2) sensors + k else listOf(k) } else listOf(k)
        val to = cat.getValue(sensors[0])
        if (to.unit != s.unit) { unit = Units.shown(to); f.forEach { it.value = "" }; dec = null }
        // Coolant and catalysts are measured alike but shown differently. Keep a unit picked by hand.
        else if (unit == Units.shown(s) && Units.shown(to) != unit) { val old = f.map { parseLimit(it.value, s, unit).getOrNull() }; unit = Units.shown(to); f.forEachIndexed { i, x -> x.value = show(old[i]) } }
    }

    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(true), containerColor = Tile) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row { Text(if (isNew) "Add widget" else "Edit widget", fontSize = 18.sp, color = Ink, modifier = Modifier.weight(1f))
                Button({
                    val v = f.map { parseLimit(it.value, s, unit) }
                    val lo = v[0].getOrNull() ?: s.min; val hi = v[1].getOrNull() ?: s.max
                    problem = when { v.any { it.isFailure } -> "Use numbers only, or leave a box empty"; lo >= hi -> "The low end of the range must be below the high end"; else -> null }
                    if (kind == Kind.TABLE) save(Widget(start.id, kind, sensors, start.portrait, start.landscape, title.ifBlank { null }, locked = start.locked))
                    else if (problem == null) save(start.copy(kind = kind, sensors = if (kind == Kind.CHART || kind == Kind.GAUGE && double) sensors else sensors.take(1), title = title.ifBlank { null }, unit = unit.takeIf { it != Units.shown(s) }, color = color,
                        min = v[0].getOrNull(), max = v[1].getOrNull(), warnLow = v[2].getOrNull(), warnHigh = v[3].getOrNull(), decimals = dec, seconds = seconds))
                }) { Text(if (isNew) "Add" else "Apply") } }
            problem?.let { Text(it, color = Warn) }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) { Kind.entries.forEachIndexed { i, k -> SegmentedButton(kind == k, { kind = k; if (k != Kind.GAUGE) double = false; if (k != Kind.TABLE) sensors = sensors.take(1) }, SegmentedButtonDefaults.itemShape(i, Kind.entries.size)) { Text(k.label) } } }
            OutlinedButton({ picking = !picking }, Modifier.fillMaxWidth()) { Text(sensors.mapNotNull { cat[it]?.name }.joinToString("\n") + if (picking) "" else "\nChange") }
            if (kind == Kind.GAUGE) FilterChip(double, { double = !double; if (double) picking = true else sensors = sensors.take(1) }, { Text("Second sensor inside") })
            if (picking) {
                if (double) Text("The first sensor is the outer ring. Tap another one to put it inside. The settings below are for the outer ring.", color = Ink2, fontSize = 12.sp)
                if (kind == Kind.CHART) Text("Up to three sensors share a chart, in one or two units. The second unit has its scale on the right. The settings below are for the first sensor and others in its unit.", color = Ink2, fontSize = 12.sp)
                if (kind == Kind.TABLE) Text("Up to $MOST sensors. The same reading from two banks shares a line.", color = Ink2, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Sensors this vehicle reports come first; the rest stay available for other vehicles.
                    fun ok(x: Sensor) = (supported == null || x.availableOn(supported, cat)) && (!x.isGps || core.settings.now.gps)
                    cat.values.sortedBy { !ok(it) }.forEach { x -> FilterChip(x.key in sensors, { pick(x.key) }, { Text(x.short, color = if (ok(x)) Ink else Ink2) }) }
                }
            }
            OutlinedTextField(title, { title = it.take(30) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Title (optional)") })
            if (kind == Kind.TABLE) return@Column
            val us = Units.options(s.unit)
            if (us.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { us.forEach { u -> FilterChip(u == unit, {
                val old = f.map { parseLimit(it.value, s, unit).getOrNull() }; unit = u; f.forEachIndexed { i, x -> x.value = show(old[i]) } }, { Text(u) }) } }
            for ((a, b) in listOf((0 to "Range from (${show(Units.end(s.min, s.unit, unit))})") to (1 to "Range to (${show(Units.end(s.max, s.unit, unit))})"), (2 to "Warn below") to (3 to "Warn above"))) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((i, l) in listOf(a, b)) OutlinedTextField(f[i].value, { f[i].value = it }, Modifier.weight(1f), singleLine = true, label = { Text(l) }, suffix = { Text(unit) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text))
            }
            if (s.isNarrowbandO2) Text("O2 voltages use the same 0 to 1 V scale on every chart unless you change the range", color = Ink2, fontSize = 12.sp)
            Text("Color", color = Ink2, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                (listOf<Int?>(null) + Colors.choices).forEach { c -> Box(Modifier.size(36.dp).clip(CircleShape).background(c?.let { Color(it) } ?: Color(0xFF333333)).border(if (c == color) 3.dp else 0.dp, if (c == color) Color.White else Color.Transparent, CircleShape).clickable { color = c }, contentAlignment = androidx.compose.ui.Alignment.Center) { if (c == null) Text("Auto", fontSize = 10.sp, color = Ink) } }
            }
            if (kind == Kind.CHART) { Text("Time shown", color = Ink2, fontSize = 13.sp); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { for (x in listOf(15, 30, 60, 120, 300)) FilterChip(x == seconds, { seconds = x }, { Text(if (x < 120) "$x s" else "${x / 60} min") }) } }
            Text("Decimals", color = Ink2, fontSize = 13.sp); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { for (x in listOf(null, 0, 1, 2)) FilterChip(x == dec, { dec = x }, { Text(x?.toString() ?: "Auto") }) }
        }
    }
}

/** The most sensors in one table. */
private const val MOST = 16

/** A new chart starts on a placeholder sensor; the first pick replaces it instead of adding to it. */
private fun isNewFirst(now: List<String>, start: Widget, isNew: Boolean) = isNew && now == start.sensors
