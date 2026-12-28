package dev.obdash.obd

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
    private val visibleBy = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    @Volatile var logged: Set<String> = emptySet()
    fun show(screen: String, keys: Set<String>) { visibleBy[screen] = keys }

    private var job: Job? = null
    private val lifecycle = Mutex()
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private class Task(val run: suspend (Elm327, AdapterInfo) -> Unit, val fail: (Exception) -> Unit)
    private val tasks = Channel<Task>(Channel.UNLIMITED)
    @Volatile var savedProtocol: Char? = null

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
    suspend fun scanCodes(): CodeScan = onLink("code scan") { e, i -> e.scanCodes(i, System.currentTimeMillis()) }
    suspend fun health(): Health = onLink("health check") { e, i -> e.health(i) }
    /** Null when cleared, otherwise why not. */
    suspend fun clearCodes(): String? = onLink<List<String>>("request") { e, i -> listOfNotNull(e.clearCodes(i)) }.firstOrNull()

    /** Readings that do not come from the adapter, such as GPS. */
    suspend fun external(s: Sample) = publish(s)

    private suspend fun run(open: () -> Transport) {
        var attempt = 0
        while (true) {
            var t: Transport? = null; var why: String; var up = false
            _link.value = Link.Connecting(++attempt)
            try {
                t = open(); t.open()
                val elm = Elm327(t); elm.reset()
                while (true) {
                    val info = elm.discover(savedProtocol)
                    if (info == null) {
                        _link.value = Link.NoVehicle(elm.problem, elm.batteryVolts())
                        withTimeoutOrNull(5000) { kick.receive() }
                        continue
                    }
                    savedProtocol = info.protocol; _info.value = info; attempt = 0; up = true
                    _link.value = Link.Connected(info); _events.emit(EngineEvent.Up(info, clock()))
                    val lost = poll(elm, info)
                    up = false; down(lost)
                    _link.value = Link.NoVehicle(lost, elm.batteryVolts())
                }
            } catch (e: CancellationException) { t?.close(); if (up) down("Stopped"); throw e
            } catch (e: BlockedException) { why = e.message!!; t?.close(); _link.value = Link.Blocked(why); kick.receive(); continue
            } catch (e: Exception) { why = e.message ?: e.javaClass.simpleName }
            t?.close()
            if (up) down(why)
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
        val planner = Planner<Int>(); val extra = Planner<String>(); var dead = 0
        fun pids(keys: Collection<String>): Set<Int> = keys.asSequence().mapNotNull { cat[it] }
            .flatMap { s -> if (s.isDerived) s.inputs.asSequence().mapNotNull { cat[it]?.pid } else sequenceOf(s.pid) }.filterNotNull()
            .filter { it in info.supported }.toSet()
        while (true) {
            cat = Sensors.catalog(info.fourBanks)
            tasks.tryReceive().getOrNull()?.let { k -> try { k.run(elm, info) } catch (e: Exception) { k.fail(LinkLost("Connection lost", e)); throw e } }
            val visible = pids(visibleBy.values.flatten())
            // With nothing to read, ask for engine speed once in a while so a dropped link is still noticed.
            val log = pids(logged).ifEmpty { if (visible.isEmpty()) setOf(0x0C) else emptySet() }
            val ask = planner.next(clock(), visible, log, { p -> byPid[p]?.minOf { it.pace } ?: Pace.SLOW }, elm.maxBatch(info))
            val shown = visibleBy.values.flatten().filter { cat[it]?.custom != null }.toSet(); val kept = logged.filter { cat[it]?.custom != null }.toSet()
            for (k in extra.next(clock(), shown, kept, { Pace.MEDIUM }, 1)) {
                val s = cat.getValue(k); extra.asked(listOf(k), clock()); val d = elm.readCustom(s.custom!!, info); extra.result(k, d != null)
                d?.let(s.decode)?.let { publish(Sample(s.key, it, s.unit, clock())) }
            }
            if (ask.isEmpty()) { delay(20); continue }
            planner.asked(ask, clock())
            val (got, reply) = elm.read(ask, info)
            val now = clock()
            if (got.isEmpty()) {
                if (++dead >= 6 && reply !is Reply.Data) return "Vehicle stopped responding"
                if (dead >= 40) return "Vehicle stopped responding"
                if (reply is Reply.BusError) delay(200)
            } else dead = 0
            // A failed batch says nothing about which PID was at fault, so only single requests count as misses.
            if (ask.size == 1) planner.result(ask[0], got.isNotEmpty()) else got.keys.forEach { planner.result(it, true) }
            for ((pid, d) in got) for (s in byPid[pid].orEmpty()) s.decode(d)?.let { publish(Sample(s.key, it, s.unit, now)) }
            for (s in cat.values) if (s.isDerived && s.inputs.any { k -> cat[k]?.pid in got }) {
                Sensors.derive(s.key) { k -> live.series(k)?.lastValue()?.takeIf { now - it.first < 3000 }?.second }
                    ?.let { publish(Sample(s.key, it, s.unit, now)) }
            }
        }
    }

    private suspend fun publish(s: Sample) { live.add(s); _events.emit(EngineEvent.Reading(s)) }
}
