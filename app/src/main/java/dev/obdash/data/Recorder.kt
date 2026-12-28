package dev.obdash.data

import dev.obdash.obd.EngineEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Recording(val id: Long, val auto: Boolean, val startElapsed: Long, val startWall: Long)

/**
 * Turns engine events into a saved session. Gaps are recorded as events, never as values.
 * [elapsed] must be a clock that keeps running in sleep and never jumps.
 */
class Recorder(private val dao: ObdDao, private val elapsed: () -> Long, private val wall: () -> Long) {
    private val lock = Mutex()
    private val _now = MutableStateFlow<Recording?>(null)
    val current: StateFlow<Recording?> = _now
    private val samples = ArrayList<SampleRow>(); private val events = ArrayList<EventRow>()

    @Volatile var autoLog = false
    /** Minutes per log file, 0 when off. While on, trips start by themselves and every reading is kept. */
    @Volatile var logEvery = 0
    @Volatile var demo = false
    @Volatile var vehicle = ""
    @Volatile var keys: Set<String> = Presets.defaultLogged
    private var runningSince: Long? = null
    private var stoppedSince: Long? = null
    private var lastData = 0L
    private var adapter: dev.obdash.obd.AdapterInfo? = null
    /** Set when the person stops a trip themselves, so automatic logging does not restart it a second later. */
    private var holdOff = false

    suspend fun start(auto: Boolean = false): Long = lock.withLock { begin(auto) }
    private suspend fun begin(auto: Boolean): Long {
        _now.value?.let { return it.id }
        val w = wall(); val e = elapsed(); val id = dao.add(Session(startedAt = w, auto = auto, demo = demo, adapter = adapter?.id ?: "", protocol = adapter?.protocolName ?: "", logEvery = logEvery, vehicle = if (demo) "" else vehicle))
        lastData = e; stoppedSince = null; if (!auto) holdOff = false
        _now.value = Recording(id, auto, e, w); mark(e, "start", if (auto) "engine running" else "manual"); flushLocked(); return id
    }

    suspend fun stop(byUser: Boolean = true) = lock.withLock { finish(if (byUser) "manual" else "automatic", byUser) }
    private suspend fun finish(why: String, byUser: Boolean) {
        val r = _now.value ?: return
        mark(elapsed(), "stop", why); flushLocked(); dao.end(r.id, r.startWall + (elapsed() - r.startElapsed)); _now.value = null
        if (byUser) holdOff = true; runningSince = null
    }

    /** Changes the data log for this and later recordings. Returns the recording it applies to, if one is running. */
    suspend fun setLog(minutes: Int): Long? = lock.withLock {
        logEvery = minutes; if (minutes > 0) holdOff = false; flushLocked()
        _now.value?.id?.also { if (minutes > 0) dao.logEvery(it, minutes) }
    }

    private fun mark(e: Long, kind: String, detail: String) { _now.value?.let { events += EventRow(sessionId = it.id, t = maxOf(0, e - it.startElapsed), kind = kind, detail = detail) } }

    suspend fun on(ev: EngineEvent): Unit = lock.withLock {
        when (ev) {
            is EngineEvent.Up -> { adapter = ev.info; mark(ev.elapsed, "connect", ev.info.protocolName); _now.value?.let { dao.describe(it.id, ev.info.id, ev.info.protocolName) } }
            is EngineEvent.Down -> { adapter = null; mark(ev.elapsed, "disconnect", ev.why); runningSince = null }
            is EngineEvent.Reading -> {
                val s = ev.sample
                if (s.key == "010C") engine(s.value, s.elapsed)
                val r = _now.value
                if (r != null && (logEvery > 0 || s.key in keys || s.key.startsWith("gps.")) && s.elapsed >= r.startElapsed) { lastData = s.elapsed; samples += SampleRow(sessionId = r.id, t = s.elapsed - r.startElapsed, sensor = s.key, value = s.value, unit = s.unit) }
            }
        }
    }

    private suspend fun engine(rpm: Double, at: Long) {
        if (rpm > 300) {
            stoppedSince = null; val since = runningSince ?: at.also { runningSince = it }
            if ((autoLog || logEvery > 0) && !holdOff && _now.value == null && at - since >= 3000) begin(true)
        } else {
            runningSince = null; val since = stoppedSince ?: at.also { stoppedSince = it }
            if (at - since > 10_000) holdOff = false // next start counts as a new trip
            if (_now.value?.auto == true && at - since >= 60_000) finish("engine off", false)
        }
    }

    /** Call about once a second. Writes what is buffered and ends sessions nothing has fed for a long time. */
    suspend fun tick() = lock.withLock {
        flushLocked()
        val r = _now.value ?: return@withLock
        val quiet = elapsed() - lastData
        if (quiet > (if (r.auto) 5 * 60_000L else 2 * 3600_000L)) finish("no data for ${quiet / 60_000} min", false)
    }

    private suspend fun flushLocked() {
        if (samples.isEmpty() && events.isEmpty()) return
        val s = samples.toList(); val e = events.toList(); dao.write(s, e); samples.clear(); events.clear()
    }

    /** After the app was killed: carry on with a recent session, or close an old one at its last reading. Returns the resumed id. */
    suspend fun recover(resumeWithinMs: Long = 10 * 60_000L): Long? = lock.withLock {
        if (_now.value != null) return@withLock _now.value!!.id
        var resumed: Long? = null
        for (s in dao.open()) {
            val end = s.startedAt + (dao.lastT(s.id) ?: 0)
            if (resumed == null && s.demo == demo && wall() - end in 0..resumeWithinMs) {
                val e = elapsed(); _now.value = Recording(s.id, s.auto, e - (wall() - s.startedAt), s.startedAt)
                lastData = e; mark(e, "resume", "app restarted"); flushLocked(); resumed = s.id
            } else dao.end(s.id, end)
        }
        resumed
    }
}
