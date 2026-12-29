@file:OptIn(ExperimentalForeignApi::class)

package dev.obdash.ios

import dev.obdash.data.Presets
import dev.obdash.data.Widget
import dev.obdash.data.json
import dev.obdash.obd.*
import dev.obdash.render.Colors
import dev.obdash.render.GaugeStyle
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.posix.CLOCK_MONOTONIC_RAW
import platform.posix.clock_gettime_nsec_np
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fputs

@Serializable data class Page(val name: String, val widgets: List<Widget>)
@Serializable data class Saved(
    val adapter: String? = null, val adapterName: String = "", val pages: List<Page> = emptyList(), /** Until the starting pages have been matched to the vehicle. */ val fit: Boolean = true,
    val protocol: String? = null, val batchCap: Int = 6, val tune: Tune = Tune(), val stats: AdapterStats = AdapterStats(),
    val look: String = "BLACK", val theme: String = "SIGNATURE", val gauges: String = "MODERN", val units: Map<String, String> = emptyMap(), val speed: PollSpeed = PollSpeed.AUTO, val page: Int = 0,
)

/** Continues counting while the phone sleeps. */
fun now(): Long = (clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW.toUInt()) / 1_000_000uL).toLong()

/** The connection, settings and recording behind the screens. */
class Core {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex(); private val guard = Lock()
    private val disk = NSUserDefaults.standardUserDefaults
    val saved = MutableStateFlow(disk.stringForKey("saved")?.let { runCatching { json.decodeFromString<Saved>(it) }.getOrNull() } ?: Saved())
    val bluetooth by lazy { Bluetooth() }
    val engine = Engine(scope, ::now)
    val demo = MutableStateFlow(false)
    /** Name of the file being written, or null. */
    val recording = MutableStateFlow<String?>(null)
    val problem = MutableStateFlow<String?>(null)
    private var log: Log? = null

    fun change(f: (Saved) -> Saved) { guard.hold { saved.value = f(saved.value); disk.setObject(json.encodeToString(saved.value), "saved") }; apply() }
    private fun apply() { val s = saved.value; Colors.use(s.look, s.theme, Colors.own[0], Colors.own[1]); GaugeStyle.now = GaugeStyle.named(s.gauges); Units.chosen = s.units; engine.speed = s.speed }

    init {
        if (saved.value.pages.isEmpty()) change { it.copy(pages = Presets.starters.map { p -> Page(p.label, Presets.page(p, null, Sensors.catalog())) }) } else apply()
        engine.onBatchCap = { n -> if (!demo.value) change { it.copy(batchCap = n) } }; engine.onSlower = { p -> if (!demo.value) change { it.copy(speed = p) } }
        scope.launch { engine.events.collect { e -> if (e is EngineEvent.Up) arrived(e.info); lock.withLock { log?.on(e) } } }
        scope.launch { while (true) { delay(1000); lock.withLock { log?.flush() } } }
        val args = NSProcessInfo.processInfo.arguments
        args.indexOf("-page").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) as? String }?.toIntOrNull()?.let { n -> change { it.copy(page = n) } }
        if ("-demo" in args) connect(null, true) else if (saved.value.adapter != null) connect(saved.value.adapter, false)
    }

    fun catalog() = Sensors.catalog(engine.info.value?.fourBanks == true)

    private fun arrived(i: AdapterInfo) {
        targets(); if (demo.value) return
        change { s -> val c = Sensors.catalog(i.fourBanks)
            s.copy(protocol = i.protocol.toString(), fit = false, pages = if (!s.fit || i.supported.isEmpty()) s.pages else s.pages.map { p ->
                Presets.starters.firstOrNull { it.label == p.name && Presets.page(it, null, Sensors.catalog()) == p.widgets }?.let { Page(p.name, Presets.page(it, i.supported, c)) } ?: p }) }
        targets()
    }
    /** The pages to show. The demo has its own, so it never touches the real ones. */
    fun pages(): List<Page> = if (demo.value) { val c = catalog(); Presets.starters.map { Page(it.label, Presets.page(it, engine.info.value?.supported, c)) } } else saved.value.pages

    /** Averaged sensors are always read, so their average is ready. While recording, everything is. */
    private fun targets() { val c = catalog(); val i = engine.info.value
        engine.logged = pages().flatMap { it.widgets }.flatMap { it.sensors }.filter { (c[it]?.averageMs ?: 0) > 0 }.toSet() +
            if (recording.value == null) emptySet() else c.values.filter { i != null && !it.isGps && it.availableOn(i.supported, c) }.map { it.key } }

    fun connect(id: String?, demoOn: Boolean) = scope.launch {
        stopRecording(); lock.withLock {
            engine.stop(); engine.forgetVehicle(); demo.value = demoOn; val s = saved.value
            if (demoOn) { engine.remember(Tune(), AdapterStats()); engine.batchCap = 6; engine.savedProtocol = null; val sim = SimAdapter(::now); engine.start { sim } }
            else if (id != null) { engine.remember(s.tune, s.stats); engine.batchCap = s.batchCap; engine.savedProtocol = s.protocol?.firstOrNull(); engine.start { BleTransport(bluetooth, id) } }
        }
    }
    fun choose(f: Found) { change { it.copy(adapter = f.id, adapterName = f.name, protocol = null, tune = Tune(), stats = AdapterStats(), batchCap = 6) }; connect(f.id, false) }
    fun forget() { change { it.copy(adapter = null) }; connect(null, false) }
    /** Keeps what was learned about the adapter when the app leaves the screen. */
    fun leaving() { if (!demo.value) change { it.copy(tune = engine.tune.value, stats = engine.stats.value) }; scope.launch { lock.withLock { log?.flush() } } }

    fun record() = scope.launch { if (recording.value != null) stopRecording() else lock.withLock {
        val dir = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true).first() as String
        val name = (if (demo.value) "demo-" else "obd-") + Clock.System.now().toString().take(19).replace(":", "").replace("T", "-") + ".csv"
        val l = Log.open("$dir/$name", demo.value); if (l == null) problem.value = "The recording could not be saved" else { log = l; recording.value = name; targets() } } }
    private suspend fun stopRecording() = lock.withLock { log?.close(); log = null; recording.value = null; targets() }
}

/** A recording, written as it happens. The same columns as on Android, so the files can be used together. */
class Log private constructor(private val file: kotlinx.cinterop.CPointer<platform.posix.FILE>) {
    private val t0 = now(); private val wall = Clock.System.now().toEpochMilliseconds()
    private fun line(at: Long, type: String, pid: String = "", name: String = "", v: String = "", u: String = "", note: String = "") { val t = maxOf(0, at - t0)
        val sec = "${t / 1000}.${(t % 1000).toString().padStart(3, '0')}"
        fputs(listOf(Instant.fromEpochMilliseconds(wall + t).toString(), sec, type, pid, name, v, u, note).joinToString(",") { if (it.any { c -> c in ",\"\n" }) "\"" + it.replace("\"", "\"\"") + "\"" else it } + "\n", file) }
    fun on(e: EngineEvent) = when (e) {
        is EngineEvent.Reading -> if (e.sample.elapsed >= t0) line(e.sample.elapsed, "sample", e.sample.key, Sensors.catalog()[e.sample.key]?.name ?: "", e.sample.value.toString(), e.sample.unit) else Unit
        is EngineEvent.Up -> line(e.elapsed, "connect", note = e.info.protocolName)
        is EngineEvent.Down -> line(e.elapsed, "disconnect", note = e.why)
    }
    fun flush() { fflush(file) }
    fun close() { line(now(), "stop", note = "manual"); fclose(file) }
    companion object { fun open(path: String, demo: Boolean): Log? = fopen(path, "w")?.let { f -> fputs("time_utc,elapsed_s,type,pid,name,value,unit,note\n", f); Log(f).apply { line(t0, "start", note = if (demo) "DEMO DATA. manual" else "manual") } } }
}
