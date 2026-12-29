package dev.obdash.obd

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

sealed interface Link {
    data object Idle : Link
    /** Something the person must fix: Bluetooth off, permission missing, no adapter chosen. */
    data class Blocked(val why: String) : Link
    data class Connecting(val attempt: Int) : Link
    data class NoVehicle(val why: String, val volts: Double?) : Link
    data class Connected(val info: AdapterInfo) : Link
    data class Waiting(val why: String, val retryAt: Long) : Link
}

class BlockedException(message: String) : Exception(message)

sealed interface EngineEvent {
    data class Reading(val sample: Sample) : EngineEvent
    data class Up(val info: AdapterInfo, val elapsed: Long) : EngineEvent
    data class Down(val why: String, val elapsed: Long) : EngineEvent
}

/** Keeps the link alive and turns it into readings. Knows nothing about Android, so tests drive it directly. */
class Engine(private val scope: CoroutineScope, private val clock: () -> Long) {
    val live = LiveStore()
    private val _link = MutableStateFlow<Link>(Link.Idle)
    val link: StateFlow<Link> = _link
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 2048, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<EngineEvent> = _events
    private val _info = MutableStateFlow<AdapterInfo?>(null)
    /** What the vehicle last said it supports. Survives a disconnect so labels stay right. */
    val info: StateFlow<AdapterInfo?> = _info

    /** Sensor keys on screen, per screen (phone, car), and sensor keys being logged. */
    private val screens = Lock()
    @Volatile private var visibleBy: Map<String, Set<String>> = emptyMap()
    @Volatile var logged: Set<String> = emptySet()
    @Volatile private var away: Set<String> = emptySet()
    fun show(screen: String, keys: Set<String>) = screens.hold { visibleBy = visibleBy + (screen to keys) }
    /** A screen that is away is not read for, but what it shows is remembered for when it comes back. */
    fun present(screen: String, here: Boolean) = screens.hold { away = if (here) away - screen else away + screen }
    private fun onScreen(): List<String> = visibleBy.filterKeys { it !in away }.values.flatten()

    private var job: Job? = null
    private val lifecycle = Mutex()
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private class Task(val run: suspend (Elm327, AdapterInfo) -> Unit, val fail: (Exception) -> Unit)
    private val tasks = Channel<Task>(Channel.UNLIMITED)
    @Volatile var savedProtocol: Char? = null
    @Volatile var speed = PollSpeed.FAST
    /** Automatic speed's memory of this adapter, and how the adapter has behaved. Both are saved by the app. */
    private val _tune = MutableStateFlow(Tune()); val tune: StateFlow<Tune> = _tune
    @Volatile private var tuner = Tuner { _tune.value = it }
    private val _stats = MutableStateFlow(AdapterStats()); val stats: StateFlow<AdapterStats> = _stats
    /** Call while stopped, or to start over. */
    fun remember(t: Tune, s: AdapterStats) { tuner = Tuner(t) { _tune.value = it }; _tune.value = t; _stats.value = s }
    /** A different vehicle: what the last one supported no longer applies. Call while stopped. */
    fun forgetVehicle() { _info.value = null; live.clear() }
    private fun count(f: (AdapterStats) -> AdapterStats) { _stats.value = f(_stats.value) }
    private fun speedName() = if (speed == PollSpeed.AUTO) "auto speed, step ${tuner.tune.level + 1}" else "${speed.label.lowercase()} speed"
    /** The most sensors this adapter takes in one request. Some freeze on six, so that is learned and kept. */
    @Volatile var batchCap = 6
    @Volatile var onBatchCap: (Int) -> Unit = {}
    /** Told when repeated quick drops made the engine slow down by itself. */
    @Volatile var onSlower: (PollSpeed) -> Unit = {}

    suspend fun start(open: () -> Transport) = lifecycle.withLock { job?.cancelAndJoin(); job = scope.launch { run(open) } }
    suspend fun stop() = lifecycle.withLock { job?.cancelAndJoin(); job = null; _link.value = Link.Idle }
    val running get() = job?.isActive == true
    fun retryNow() { kick.trySend(Unit) }

    /** Runs something over the live link, between readings. Fails rather than returning nothing when not connected. */
    private suspend fun <T> onLink(what: String, block: suspend (Elm327, AdapterInfo) -> T): T {
        if (_link.value !is Link.Connected) throw LinkLost("Not connected to the vehicle")
        val d = CompletableDeferred<T>(); tasks.send(Task({ e, i -> d.complete(block(e, i)) }) { d.completeExceptionally(it) })
        return withTimeoutOrNull(90_000) { d.await() } ?: throw LinkLost("The $what took too long")
    }
    suspend fun scanCodes(): CodeScan = onLink("code scan") { e, i -> e.scanCodes(i, kotlin.time.Clock.System.now().toEpochMilliseconds()) }
    suspend fun health(): Health = onLink("health check") { e, i -> e.health(i) }
    suspend fun readVin(): String? = onLink<List<String>>("VIN request") { e, i -> listOfNotNull(e.readVin(i)) }.firstOrNull()
    /** Modules that can be asked for brand-specific codes, the engine computer first. Blank means asking without an address. */
    suspend fun modules(): List<String> = onLink("module search") { e, i -> e.modules(i) }
    /** Tries some codes on one module. Refuses while the vehicle moves, unless [moving], or when its battery runs low. */
    suspend fun probe(module: String, codes: List<String>, moving: Boolean = false): Finder.Turn = onLink("search") { e, i ->
        val alive = listOf(0x0C, 0x0D).filter { it in i.supported }
        suspend fun look() = alive.flatMap { e.read(listOf(it), i).first.toList() }.toMap()
        val now = if (alive.isEmpty()) emptyMap() else look().ifEmpty { look() }
        val volts = if (now[0x0C]?.all { it == 0 } == true) e.batteryVolts() else null
        when {
            alive.isNotEmpty() && now.isEmpty() -> Finder.Turn.Stop("The vehicle stopped answering. Check that the ignition is on.")
            !moving && (now[0x0D]?.getOrNull(0) ?: 0) > 0 -> Finder.Turn.Stop("Paused because the vehicle is moving. Continue when it is parked.")
            volts != null && volts < Finder.LOW_VOLTS -> Finder.Turn.Stop("Paused because the battery is down to $volts V. Start the engine or continue later.")
            else -> Finder.Turn.Got(e.probe(module, codes, i))
        }
    }
    /** Null when cleared, otherwise why not. */
    suspend fun clearCodes(): String? = onLink<List<String>>("request") { e, i -> listOfNotNull(e.clearCodes(i)) }.firstOrNull()

    /** Readings that do not come from the adapter, such as GPS. */
    suspend fun external(s: Sample) = publish(s)

    private suspend fun run(open: () -> Transport) {
        var attempt = 0; var quickDrops = 0; var upAt = 0L; var used = speed; var usedName = ""
        while (true) {
            var t: Transport? = null; var why: String; var up = false; var elm: Elm327? = null; var before = 0; var tooMany = false
            _link.value = Link.Connecting(++attempt)
            try {
                t = open(); t.open()
                elm = Elm327(t); elm.reset()
                while (true) {
                    elm.pauseMs = 0
                    val info = elm.discover(savedProtocol)
                    if (info == null) {
                        _link.value = Link.NoVehicle(elm.problem, elm.batteryVolts())
                        withTimeoutOrNull(5000) { kick.receive() }
                        continue
                    }
                    savedProtocol = info.protocol; _info.value = info; attempt = 0; up = true; upAt = clock(); used = speed; usedName = speedName(); before = elm.requests; tuner.connected(clock())
                    _link.value = Link.Connected(info); _events.emit(EngineEvent.Up(info, clock()))
                    val lost = try { poll(elm, info) } catch (e: AdapterRestarted) { count { it.copy(restarts = it.restarts + 1) }; tuner.errors(clock(), 1); e.message!! }
                    up = false; down(lost)
                    _link.value = Link.NoVehicle(lost, elm.batteryVolts())
                    elm.reset() // Reconnect from a clean start; if the adapter itself is stuck this fails and Bluetooth is reopened.
                }
            } catch (e: CancellationException) { t?.close(); if (up) down("Stopped"); throw e
            } catch (e: BlockedException) { why = e.message!!; t?.close(); _link.value = Link.Blocked(why); kick.receive(); continue
            } catch (e: Exception) { why = e.message ?: e::class.simpleName ?: "Unknown problem"
                if (up) { val n = elm?.lastBatch ?: 0; usedName = speedName()
                    if (e is AdapterFroze && n > SAFE_BATCH && n > elm!!.provenBatch) { tooMany = true; batchCap = SAFE_BATCH; onBatchCap(SAFE_BATCH) }
                    else { count { if (e is AdapterFroze) it.copy(freezes = it.freezes + 1) else it.copy(drops = it.drops + 1) }; if (speed == PollSpeed.AUTO) tuner.lost(clock()) } } }
            t?.close()
            if (up) {
                val ms = clock() - upAt
                down("$why (after ${ms / 1000} s and ${(elm?.requests ?: 0) - before} requests at $usedName)")
                // One quick drop can be a key turned off or a phone carried away. Two in a row look like an overworked adapter.
                if (ms >= QUICK_DROP_MS || tooMany) quickDrops = 0 else if (++quickDrops >= 2) { quickDrops = 0
                    if (speed == used) speed.slower?.let { speed = it; onSlower(it) } }
            }
            val wait = longArrayOf(1000, 2000, 4000, 8000, 15000)[minOf(attempt, 4)]
            _link.value = Link.Waiting(why, clock() + wait)
            if (withTimeoutOrNull(wait) { kick.receive() } != null) attempt = 0
        }
    }

    private suspend fun down(why: String) {
        val now = clock(); live.gap(now); _events.emit(EngineEvent.Down(why, now))
        while (true) { (tasks.tryReceive().getOrNull() ?: break).fail(LinkLost("Connection lost")) }
    }

    /** Polls until the vehicle goes quiet (returns why). Link failures come out as exceptions. */
    private suspend fun poll(elm: Elm327, info: AdapterInfo): String {
        var cat = Sensors.catalog(info.fourBanks); val byPid = cat.values.filter { it.pid != null }.groupBy { it.pid!! }
        val planner = Planner<Int>(); val extra = Planner<String>()
        var damaged = 0 // Bad replies count only once a good one follows; at the end of a drive they just mean the key is off.
        var failingSince: Long? = null // When the current unbroken run of failed requests began.
        fun pids(keys: Collection<String>): Set<Int> = keys.asSequence().mapNotNull { cat[it] }
            .flatMap { s -> if (s.isDerived) s.inputs.asSequence().mapNotNull { cat[it]?.pid } else sequenceOf(s.pid) }.filterNotNull()
            .filter { it in info.supported }.toSet()
        while (true) {
            cat = Sensors.catalog(info.fourBanks); val pace = speed.step ?: tuner.step(batchCap); elm.pauseMs = pace.pauseMs
            tasks.tryReceive().getOrNull()?.let { k -> try { k.run(elm, info) } catch (e: Exception) { k.fail(LinkLost("Connection lost", e)); throw e } }
            val visible = pids(onScreen())
            // With nothing to read, ask for engine speed once in a while so a dropped link is still noticed.
            val log = pids(logged).ifEmpty { if (visible.isEmpty()) setOf(0x0C) else emptySet() }
            val ask = planner.next(clock(), visible, log, { p -> byPid[p]?.minOf { it.pace } ?: Pace.SLOW }, minOf(pace.batch, batchCap, elm.maxBatch(info)))
            val shown = onScreen().filter { cat[it]?.custom != null }.toSet(); val kept = logged.filter { cat[it]?.custom != null }.toSet()
            for (k in extra.next(clock(), shown, kept, { if (it in shown) Pace.MEDIUM else cat[it]?.pace ?: Pace.MEDIUM }, 1)) {
                val s = cat.getValue(k); extra.asked(listOf(k), clock()); val d = elm.readCustom(s.custom!!, info); extra.result(k, d != null)
                d?.let(s.decode)?.let { publish(Sample(s.key, it, s.unit, clock())) }
            }
            if (ask.isEmpty()) { delay(20); continue }
            val askedAt = clock(); planner.asked(ask, askedAt)
            val (got, reply) = elm.read(ask, info)
            val now = clock(); if (reply is Reply.Garbled || reply is Reply.BusError) damaged++
            count { it.copy(requests = it.requests + 1, errors = it.errors + if (got.isNotEmpty()) damaged else 0) }
            if (got.isNotEmpty()) { if (speed == PollSpeed.AUTO) { if (damaged > 0) tuner.errors(now, damaged) else tuner.clean(now, batchCap) }; damaged = 0 }
            val alreadyFailing = failingSince != null
            if (got.isEmpty()) {
                val since = failingSince ?: askedAt.also { failingSince = it }
                if (now - since >= GIVE_UP_MS) {
                    // The sensors on screen may just be ones this vehicle never answers, so ask for engine speed before giving up.
                    if (0x0C in ask || 0x0C !in info.supported || elm.read(listOf(0x0C), info).first.isEmpty()) return "Vehicle stopped responding"
                    failingSince = null
                }
                if (alreadyFailing || reply is Reply.BusError) delay(250)
            } else failingSince = null
            // A failed batch says nothing about which PID was at fault, so only single requests count as misses.
            // Nor does a request that fails while everything else does too.
            if (ask.size == 1) { if (got.isNotEmpty() || !alreadyFailing) planner.result(ask[0], got.isNotEmpty()) } else got.keys.forEach { planner.result(it, true) }
            for ((pid, d) in got) for (s in byPid[pid].orEmpty()) s.decode(d)?.let { publish(Sample(s.key, it, s.unit, now)) }
            for (s in cat.values) if (s.isDerived && s.inputs.any { k -> cat[k]?.pid in got }) {
                Sensors.derive(s.key) { k -> live.series(k)?.lastValue()?.takeIf { now - it.first < if (cat[k]?.pace == Pace.SLOW) SLOW_FRESH_MS else 3000 }?.second }
                    ?.let { publish(Sample(s.key, it, s.unit, now)) }
            }
        }
    }

    companion object { /** How long every request must fail before the connection counts as lost. */ const val GIVE_UP_MS = 10_000L
        const val QUICK_DROP_MS = 60_000L
        const val SAFE_BATCH = 3
        /** Slow sensors are read every 5 s, so what is worked out from them must accept a reading that old, and one missed turn. */
        const val SLOW_FRESH_MS = 12_000L }

    private suspend fun publish(s: Sample) { live.add(s); _events.emit(EngineEvent.Reading(s)) }
}
