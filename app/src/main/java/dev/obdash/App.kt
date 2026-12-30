package dev.obdash

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.util.Log
import dev.obdash.bt.Bt
import dev.obdash.data.Dashboard
import dev.obdash.data.Db
import dev.obdash.data.Presets
import dev.obdash.data.Recorder
import dev.obdash.data.ScanRow
import dev.obdash.data.Export
import dev.obdash.data.Settings
import dev.obdash.data.DataLog
import dev.obdash.data.DownloadsSink
import dev.obdash.data.RunRow
import dev.obdash.data.Upload
import dev.obdash.data.ReadVin
import dev.obdash.data.Vehicle
import dev.obdash.data.Vin
import dev.obdash.data.VehicleStore
import dev.obdash.obd.Alarms
import dev.obdash.obd.DtcKind
import dev.obdash.obd.PerformanceTimer
import dev.obdash.obd.Sample
import dev.obdash.service.Beeper
import dev.obdash.service.Gps
import dev.obdash.obd.BlockedException
import dev.obdash.obd.CodeScan
import dev.obdash.obd.Engine
import dev.obdash.obd.EngineEvent
import dev.obdash.obd.Link
import dev.obdash.obd.Sensors
import dev.obdash.obd.SimAdapter
import dev.obdash.service.ObdService
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class App : Application() {
    lateinit var core: Core; private set
    override fun onCreate() { super.onCreate(); core = Core(this) }
}

val Context.core get() = (applicationContext as App).core

/** The one shared connection, recorder and store behind the phone screens, the car screen and the notification. */
class Core(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("ObdDash", "background task failed", e) })
    val clock = { SystemClock.elapsedRealtime() }
    val settings = Settings(app)
    val dao = Db.open(app).dao()
    val vehicles = VehicleStore(app)
    /** The vehicle in use, by [dev.obdash.data.Vehicle.title]. The demo is not anyone's vehicle, so it has none. */
    fun vehicleTitle() = if (_demo.value) "" else vehicles.get(settings.now.vehicle)?.let { if (it.temporary) "${it.title.ifEmpty { "Vehicle" }} (temporary)" else it.title }.orEmpty()
    /** The dashboards of the vehicle in use. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val pages = settings.flow.map { it.vehicle }.distinctUntilChanged().flatMapLatest { dao.dashboards(it) }
    /** True while a dashboard is being edited; a recognized vehicle must not pull it away. */
    @Volatile var editing = false
    val engine = Engine(scope, clock)
    val recorder = Recorder(dao, clock) { System.currentTimeMillis() }
    val dataLog = DataLog(dao, DownloadsSink(app), { settings.now.uploadUrl.isNotEmpty() }) { recorder.current.value?.let { it.id to clock() - it.startElapsed } }
    private val gps = Gps(app) { l -> scope.launch { l.forEach { engine.external(it) } } }
    private val alarms = Alarms()
    private val shown = dev.obdash.render.LiveSource(engine.live)
    /** Averaged sensors on any page. They are always asked for, so turning to their page shows the average at once. */
    @Volatile private var averaged: Set<String> = emptySet()
    @Volatile private var warnings: List<dev.obdash.data.Widget> = emptyList()
    val timer = PerformanceTimer()
    /** True while the timing screen is open; ordinary driving is not timed. */
    @Volatile var timing = false
    private val _demo = MutableStateFlow(false)
    /** True only after someone chooses demo mode, and only until the app closes. */
    val demo: StateFlow<Boolean> = _demo

    private val users = MutableStateFlow<Set<String>>(emptySet())
    private val lock = Mutex()
    private var idleSince = 0L

    val finder = dev.obdash.obd.Finder(engine, clock)
    private var finding: kotlinx.coroutines.Job? = null
    private val _offer = kotlinx.coroutines.flow.MutableStateFlow<Offer?>(null); val offer: kotlinx.coroutines.flow.StateFlow<Offer?> = _offer
    private val firstRun = !vehicles.saved
    /** Forgets temporary vehicles left from the last run, before anything reads the settings. Returns whose dashboards to delete. */
    private fun dropTemporary(): List<Long> { val l = vehicles.flow.value; val stay = l.firstOrNull { !it.temporary } ?: return emptyList()
        return l.filter { it.temporary }.map { t -> if (settings.now.vehicle == t.id) settings.useVehicle(l.firstOrNull { it.id == t.back && !it.temporary }?.id ?: stay.id)
            vehicles.remove(t.id); settings.dropVehicle(t.id); t.id } }
    init {
        val gone = dropTemporary(); vehicles.get(settings.now.start)?.let { settings.useVehicle(it.id) }
        engine.batchCap = settings.now.batchCap; engine.onBatchCap = { if (!_demo.value) settings.batchCap(it) }
        engine.speed = settings.now.speed; engine.onSlower = { if (!_demo.value) settings.speed(it) }
        loadSearch(); dev.obdash.render.GaugeStyle.now = dev.obdash.render.GaugeStyle.named(settings.now.gauges)
        Sensors.setCustom(settings.now.custom); dev.obdash.render.Colors.use(settings.now)
        scope.launch {
            gone.forEach { dao.deleteDashboards(it) }
            if (!settings.throttleAdded) { for (d in dao.dashboardsNow()) Presets.addThrottle(d.name, d.parsed())?.let { dao.save(Dashboard.of(d.name, d.position, it, d.id, d.vehicle)) }; settings.throttleAdded = true }
            val v = settings.now.vehicle; val had = dao.dashboardsNow(v)
            // Someone updating from before vehicles existed keeps everything, under the name of the setup they had.
            vehicles.add("", v); if (firstRun && had.any { it.name == Presets.Page.RAM.label }) vehicles.update(v) { it.copy(name = Presets.Page.RAM.label) }
            if (had.isEmpty()) { settings.fit = true; startingPage(v) }
        }
        scope.launch { settings.flow.collect { engine.speed = it.speed; engine.batchCap = it.batchCap; recorder.autoLog = it.autoLog; recorder.keys = it.logged; recorder.logEvery = it.dataLog; Sensors.setCustom(it.custom); logTargets() } }
        scope.launch { pages.collect { l -> val ws = l.flatMap { it.parsed() }; warnings = ws.filter { it.warnLow != null || it.warnHigh != null }; val c = Sensors.catalog(); averaged = ws.flatMap { it.sensors }.filter { (c[it]?.averageMs ?: 0) > 0 }.toSet(); logTargets() } }
        scope.launch { recorder.current.collect { logTargets() } }
        scope.launch { combine(settings.flow, vehicles.flow) { p, l -> l.firstOrNull { it.id == p.vehicle }?.name.orEmpty() }.collect { recorder.vehicle = it } }
        scope.launch { engine.events.collect { ev -> if (ev is EngineEvent.Up && !_demo.value) settings.protocol(ev.info.protocol); if (ev is EngineEvent.Up) { logTargets(); if (!_demo.value) arrived() }; recorder.on(ev); if (ev is EngineEvent.Reading) react(ev.sample) } }
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { if (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) == BluetoothAdapter.STATE_ON) engine.retryNow() }
        }, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
    }

    /** Logged sensors are only asked for while recording; automatic logging needs engine speed to spot a trip. */
    private fun logTargets() {
        val s = settings.now; val want = mutableSetOf<String>()
        if (s.autoLog || s.dataLog > 0 || recorder.current.value != null) want += "010C"
        if (recorder.current.value != null) want += if (s.dataLog > 0) available().map { it.key } else s.logged
        // Warnings on pages that are not in front still have to be watched if they are meant to be heard.
        if (s.sound) want += warnings.flatMap { it.sensors }
        engine.logged = want + averaged
    }

    /** Every reading this vehicle offers, or everything the app knows while that is still unknown. */
    fun available(): List<dev.obdash.obd.Sensor> { val c = catalog(); val i = engine.info.value
        return c.values.filter { (i == null || it.availableOn(i.supported, c)) && (!it.isGps || settings.now.gps) } }

    private fun react(s: Sample) {
        if (s.key == "010D" && timing) timer.add(s.elapsed, s.value)?.let { r -> scope.launch { dao.add(RunRow(at = System.currentTimeMillis(), demo = _demo.value, zeroTo60 = r.zeroTo60, eighth = r.eighth, eighthMph = r.eighthMph, quarter = r.quarter, quarterMph = r.quarterMph)) } }
        val w = warnings.filter { s.key in it.sensors }
        if (w.isEmpty() || !settings.now.sound) return
        // The same value the gauge shows, so a beep and the screen never disagree.
        val v = catalog()[s.key]?.let { shown.show(it, s.elapsed) }?.second ?: s.value
        if (alarms.check(s.key, w.any { it.warns(v) }, s.elapsed)) scope.launch { warnSound() }
    }

    private suspend fun startingPage(v: Long) = dao.addAll(Presets.starters.mapIndexed { i, p -> Dashboard.of(p.label, i, Presets.page(p, null, Sensors.catalog()), vehicle = v) })

    /** Just connected: fit untouched starting pages to the vehicle, once, and look for a known VIN if asked to. */
    private suspend fun arrived() {
        val i = engine.info.value ?: return; val v = settings.now.vehicle
        if (settings.fit && i.supported.isNotEmpty()) { settings.fit = false; val old = Presets.basic()
            for (d in dao.dashboardsNow(v)) { val had = d.parsed()
                val w = if (had == old) Presets.fit(had, i.supported, catalog(), true) else Presets.starters.firstOrNull { Presets.page(it, null, Sensors.catalog()) == had }?.let { Presets.page(it, i.supported, catalog()) } ?: continue
                if (w.isNotEmpty() && w != had) dao.save(Dashboard.of(d.name, d.position, w, d.id, v)) } }
        val mode = settings.now.readVin; val switch = mode == ReadVin.ANY || mode == ReadVin.KNOWN && vehicles.flow.value.size > 1; val offer = !_demo.value && !settings.offered
        if (switch || offer) scope.launch {
            val vin = if (!switch && settings.kind != null) null else try { engine.readVin() } catch (e: java.io.IOException) { return@launch }
            val cur = vehicles.get(v) ?: return@launch; val other = vin != null && cur.vin != vin && (cur.vin.isNotEmpty() || vehicles.flow.value.any { it.vin == vin })
            if (offer && settings.now.vehicle == v && !(switch && other)) { if (settings.kind == null) settings.kind = Vin.kind(vin); _offer.value = Offer(v, Vin.about(settings.kind!!), known().size) }
            if (!switch || vin == null) return@launch
            if (editing || settings.now.vehicle != v || cur.vin == vin) return@launch
            val known = vehicles.flow.value.firstOrNull { it.vin == vin }
            if (known != null) switchVehicle(known.id)
            else if (mode == ReadVin.ANY) { if (Vin.problem(vin) == null && vin !in declined) ask(vinFound(vin)) }
            // An unknown vehicle must not run under another one's name if there is a default to fall back to.
            else if (cur.vin.isNotEmpty()) vehicles.get(settings.now.start)?.let { switchVehicle(it.id) }
        }
    }

    /** Shown once per vehicle: CLUNK can look for more sensors, or already has [known] for this kind of vehicle. */
    data class Offer(val vehicle: Long, val about: String?, val known: Int)
    fun offerSeen() { settings.offered = true; _offer.value = null }

    /** The demo's search is never saved, and never shown for a real vehicle. */
    private fun loadSearch() { finding?.cancel(); finder.load(if (_demo.value) dev.obdash.obd.Search() else settings.search) }
    private fun find(f: suspend ((dev.obdash.obd.Search) -> Unit) -> Unit) {
        if (finding?.isActive == true) return
        val demo = _demo.value; val v = settings.now.vehicle
        finding = scope.launch { f { s -> if (!demo && settings.now.vehicle == v) settings.search = s } }
    }
    fun startSearch() { if (!_demo.value) offerSeen(); find { save ->
        val kind = if (_demo.value) "" else try { Vin.kind(engine.readVin()) } catch (e: java.io.IOException) { finder.say("Connect to the vehicle first."); return@find }
        val had = finder.state.value.search.kind
        if (kind.isNotEmpty() && had.isNotEmpty() && kind != had) { finder.say("This is a different kind of vehicle than the one searched before. Add it under Vehicles to keep them apart."); return@find }
        if (kind.isNotEmpty()) settings.kind = kind
        finder.search(kind, _demo.value, save) } }
    fun recheckSearch() = find { finder.recheck(it) }
    fun stopSearch() { finding?.cancel() }
    /** Codes already worked out for this kind of vehicle, which come with the app, minus the ones added. */
    fun known(): List<dev.obdash.obd.CustomSensor> { val k = settings.kind.orEmpty(); if (k.isEmpty() || _demo.value) return emptyList()
        val t = try { app.assets.open("known/$k.csv").bufferedReader().use { it.readText() } } catch (e: java.io.IOException) { return emptyList() }
        return dev.obdash.obd.CustomSensor.importTorque(t, 1).first.filter { n -> settings.now.custom.none { it.request == n.request && it.module == n.module && it.formula == n.formula } } }
    /** Adds sensors to this vehicle, so they can go on dashboards and are saved by the data log. */
    fun addCustom(l: List<dev.obdash.obd.CustomSensor>) { if (_demo.value) return; val had = settings.now.custom; val next = (had.maxOfOrNull { it.id } ?: 0) + 1
        settings.custom(had + l.mapIndexed { i, s -> s.copy(id = next + i) }) }

    /** Tests put a simulated adapter here in place of Bluetooth. */
    @androidx.annotation.VisibleForTesting @Volatile var stand: dev.obdash.obd.Transport? = null
    private val moving = Mutex()
    suspend fun switchVehicle(id: Long): Unit = moving.withLock {
        if (id == settings.now.vehicle || vehicles.get(id) == null) return
        val left = vehicles.get(settings.now.vehicle)?.takeIf { it.temporary }
        recorder.stop(false); disconnect(); _demo.value = false; settings.useVehicle(id); engine.forgetVehicle(); _offer.value = null; _asking.value = null; loadSearch()
        if (dao.dashboardsNow(id).isEmpty()) { settings.fit = true; startingPage(id) }
        left?.let { vehicles.remove(it.id); dao.deleteDashboards(it.id); settings.dropVehicle(it.id) }
        if (settings.now.adapter != null) { connect(); ensureRunning() }
    }
    /** What to ask after [vin] was read while [vehicle] was in use. [saved] is another vehicle that already has this VIN; [fresh] means saving adds a vehicle, because this one was named or read before. */
    data class VinFound(val vin: String, val vehicle: Long, val saved: Vehicle?, val fresh: Boolean)
    /** Null if the vehicle in use already has this VIN. */
    fun vinFound(vin: String): VinFound? { val v = vehicles.get(settings.now.vehicle) ?: return null
        return if (v.vin == vin) null else VinFound(vin, v.id, vehicles.flow.value.firstOrNull { it.vin == vin }, !v.blank) }
    private val _asking = MutableStateFlow<VinFound?>(null)
    /** A VIN that was read and waits for the person to say whose it is. */
    val asking: StateFlow<VinFound?> = _asking
    private val declined = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    fun ask(f: VinFound?) { _asking.value = f }
    /** Not asked about again on its own until the app restarts. */
    fun decline(f: VinFound) { declined += f.vin; _asking.value = null }
    /** The person confirmed the vehicle and wants to keep it. [mine] puts the VIN on the vehicle in use, which keeps its name. [looked] is what NHTSA said, if asked. */
    suspend fun saveVin(f: VinFound, name: String = Vin.summary(f.vin).orEmpty(), start: Boolean = false, looked: Vehicle? = null, mine: Boolean = false) { _asking.value = null; if (settings.now.vehicle != f.vehicle) return
        if (f.saved != null) return switchVehicle(f.saved.id)
        if (f.fresh && !mine) addVehicle(name, f.vin)
        val id = settings.now.vehicle; vehicles.update(id) { val v = it.withVin(f.vin); v.copy(name = if (mine) v.name else name, details = looked?.let { l -> listOfNotNull(l.name, l.details).joinToString(", ") }, model = looked?.model) }
        if (start) settings.start(id) }
    /** The person confirmed the vehicle but does not want to keep it. */
    suspend fun borrowVehicle(f: VinFound, name: String = Vin.summary(f.vin).orEmpty()) { _asking.value = null; if (settings.now.vehicle != f.vehicle) return
        addVehicle(name, f.vin, vehicles.get(f.vehicle)?.back ?: f.vehicle) }
    /** Turns the temporary vehicle into a saved one, with everything changed on it since. */
    fun keepVehicle(id: Long) = vehicles.update(id) { it.copy(back = null) }
    suspend fun addVehicle(name: String, vin: String = "", back: Long? = null) { val id = vehicles.add(name, vin = vin, back = back); startingPage(id); settings.newVehicle(id); switchVehicle(id) }
    /** Asks NHTSA which recalls it lists for this model, and leaves them with the vehicle. Only ever started by the person. The service is slow, so it carries on if they leave the page. */
    suspend fun checkRecalls(id: Long, m: dev.obdash.data.Model) = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) { val l = dev.obdash.data.Recalls.find(m)
        vehicles.update(id) { if (it.model == m) it.copy(recalls = l, checked = System.currentTimeMillis()) else it } }
    /** Deletes a vehicle with its dashboards. Recordings are kept. The last one cannot be deleted. */
    suspend fun deleteVehicle(id: Long) {
        val l = vehicles.flow.value; val other = l.firstOrNull { it.id != id && !it.temporary && it.id == vehicles.get(id)?.back } ?: l.firstOrNull { it.id != id && !it.temporary } ?: return
        if (id == settings.now.vehicle) switchVehicle(other.id)
        vehicles.remove(id); dao.deleteDashboards(id); settings.dropVehicle(id); if (settings.now.start == id) settings.start(0)
    }
    /** Adds a ready-made page at the end. */
    suspend fun addDashboard(p: Presets.Page) {
        val v = settings.now.vehicle; val l = dao.dashboardsNow(v); val name = if (p == Presets.Page.BLANK) "Dashboard ${l.size + 1}" else p.label
        dao.save(Dashboard.of(name, (l.maxOfOrNull { it.position } ?: -1) + 1, Presets.page(p, engine.info.value?.supported, catalog()), vehicle = v))
    }

    /** Switches the data log. A trip that only existed for it ends; any other recording carries on without files. */
    fun setDataLog(minutes: Int) { scope.launch {
        settings.dataLog(minutes); val id = recorder.setLog(minutes); logTargets()
        if (minutes == 0 && id != null) { if (recorder.current.value?.auto == true && !settings.now.autoLog) recorder.stop(false) else dataLog.finish(id) }
    } }

    /** Plays the chosen warning sound. False if the phone could not open it and a built-in played instead. */
    suspend fun warnSound() = settings.now.let { Beeper.play(app, it.warnSound, it.warnVolume) }

    fun setGps(on: Boolean) { settings.gps(on); gps.set(on && alive); if (alive) ensureRunning() }

    fun catalog() = Sensors.catalog(engine.info.value?.fourBanks == true)

    /** A screen that shows readings came up. Starts the background connection, which outlives the screen while needed. */
    fun attach(who: String) {
        engine.present(who, true)
        users.value += who
        if (settings.now.adapter != null || _demo.value) ensureRunning()
    }

    private var keeper: kotlinx.coroutines.Job? = null
    val alive get() = keeper?.isActive == true

    /**
     * Connects and stays connected while anything needs it. The service only keeps the process from being
     * killed meanwhile; without the Bluetooth permission Android will not allow it, and the screen says why.
     */
    @Synchronized fun ensureRunning(startService: Boolean = true) {
        if (!alive) keeper = scope.launch { connect(); while (stillNeeded()) { tick(); delay(1000) }; gps.set(false); disconnect() }
        if (startService && Bt.hasPermission(app)) ObdService.start(app)
    }
    fun detach(who: String) { users.value -= who; engine.present(who, false) }

    private suspend fun connect() = lock.withLock {
        recorder.demo = _demo.value
        if (engine.running) return@withLock
        if (_demo.value) engine.remember(dev.obdash.obd.Tune(), dev.obdash.obd.AdapterStats()) else engine.remember(settings.tune(), settings.stats())
        if (!_demo.value) recorder.recover()
        engine.speed = settings.now.speed; engine.batchCap = settings.now.batchCap
        engine.savedProtocol = if (_demo.value) null else settings.now.protocol
        if (_demo.value) { val sim = SimAdapter(clock); engine.start { sim } }
        else engine.start { stand?.let { return@start it }; val a = settings.now.adapter ?: throw BlockedException("No adapter chosen"); Bt.open(app, a.address, a.radio, a.addressType, settings::addressType) }
    }

    private suspend fun disconnect() = lock.withLock { val was = engine.running; engine.stop(); if (was) keepLearned(0) }
    private var learnedAt = 0L
    private fun keepLearned(every: Long) { val now = clock(); if (!_demo.value && now - learnedAt >= every) { learnedAt = now; settings.learned(engine.tune.value, engine.stats.value) } }
    /** Forgets what was learned about the adapter, for one that was reseated or replaced by a twin. */
    fun startOver() { engine.remember(dev.obdash.obd.Tune(), dev.obdash.obd.AdapterStats()); if (!_demo.value) settings.forgetLearned() else engine.batchCap = 6 }

    /** Frees the adapter so setup can talk to it. */
    suspend fun release() { recorder.stop(false); disconnect() }
    fun useAdapter() { scope.launch { restart(false) } }
    fun setDemo(on: Boolean) { scope.launch { restart(on) } }
    private suspend fun restart(demoOn: Boolean) {
        // Not the person stopping a trip: automatic recording may carry on with the new adapter.
        recorder.stop(false); disconnect(); engine.live.clear(); _demo.value = demoOn; loadSearch()
        if (demoOn || settings.now.adapter != null) { connect(); ensureRunning() }
    }

    fun toggleRecording() { scope.launch { if (recorder.current.value != null) recorder.stop() else recorder.start() } }

    /** True while the background connection still has a reason to exist. Checked once a second by the service. */
    private fun stillNeeded(): Boolean {
        val now = clock()
        val busy = users.value.isNotEmpty() || finding?.isActive == true || recorder.current.value != null || ((settings.now.autoLog || settings.now.dataLog > 0) && engine.link.value is Link.Connected && !_demo.value)
        if (busy) { idleSince = now; return true }
        if (idleSince == 0L) idleSince = now
        // With automatic logging on, wait longer: the phone may be pocketed before the engine starts.
        return now - idleSince < if ((settings.now.autoLog || settings.now.dataLog > 0) && !_demo.value) 10 * 60_000L else 60_000L
    }

    suspend fun scan(): Pair<CodeScan, String> {
        val c = engine.scanCodes(); val i = engine.info.value; val h = runCatching { engine.health() }
        val text = Export.report(c, _demo.value, i?.let { "${it.id}, ${it.protocolName}" }, h.getOrNull(), h.exceptionOrNull()?.message)
        dao.add(ScanRow(takenAt = c.takenAt, demo = _demo.value, body = text)); return c to text
    }

    /** Saves a scan, erases, then scans again so the result is seen rather than assumed. Returns why not, or null. */
    suspend fun clearCodes(): String? {
        val before = scan().first
        before.unanswered[DtcKind.STORED]?.let { return "Nothing was cleared, because the stored codes could not be read and saved first ($it)" }
        engine.clearCodes()?.let { return it }
        scan(); return null
    }

    private var filing: kotlinx.coroutines.Job? = null
    private suspend fun tick() {
        recorder.tick(); gps.set(settings.now.gps); if (engine.running) keepLearned(15_000)
        // On its own, so that writing a long file never holds up the readings.
        if (filing?.isActive != true) filing = scope.launch { if (dataLog.tick(clock()) > 0) upload() }
    }
    fun upload() { if (settings.now.uploadUrl.isNotEmpty()) Upload.schedule(app, settings.now.uploadWifi) }
    fun launch(b: suspend () -> Unit) = scope.launch { b() }
}
