package dev.obdash.obd

data class Run(val zeroTo60: Double?, val eighth: Double?, val eighthMph: Double?, val quarter: Double?, val quarterMph: Double?) {
    val any get() = zeroTo60 != null || eighth != null
}

/**
 * Times acceleration from a standstill using the vehicle's own speed signal. Times between two readings are
 * interpolated; a gap of more than a second cancels the run instead of guessing across it.
 */
class PerformanceTimer {
    enum class State { MOVING, READY, RUNNING }
    var state = State.MOVING; private set
    var run = Run(null, null, null, null, null); private set
    var elapsed = 0.0; private set
    private var t0 = 0L; private var last: Pair<Long, Double>? = null; private var dist = 0.0; private var peak = 0.0

    /** Returns a finished run, once. [kmh] from PID 0D. */
    fun add(t: Long, kmh: Double): Run? {
        val prev = last; last = t to kmh
        if (kmh == 0.0) { val done = if (state == State.RUNNING && run.any) run else null; state = State.READY; dist = 0.0; peak = 0.0; elapsed = 0.0; if (done != null) finished = done; run = Run(null, null, null, null, null); return done }
        if (state == State.MOVING || prev == null) return null
        if (t - prev.first > 1000) return stop()
        if (state == State.READY) { state = State.RUNNING; t0 = prev.first; dist = 0.0 }
        val dt = (t - prev.first) / 1000.0; val v0 = prev.second / 3.6; val v1 = kmh / 3.6; val d0 = dist; dist += (v0 + v1) / 2 * dt
        elapsed = (t - t0) / 1000.0; peak = maxOf(peak, kmh)
        fun at(f: Double) = (prev.first - t0) / 1000.0 + f * dt
        if (run.zeroTo60 == null && kmh >= MPH60) run = run.copy(zeroTo60 = at((MPH60 - prev.second) / (kmh - prev.second)))
        if (run.eighth == null && dist >= EIGHTH) { val f = (EIGHTH - d0) / (dist - d0); run = run.copy(eighth = at(f), eighthMph = (prev.second + f * (kmh - prev.second)) * 0.621371) }
        if (run.quarter == null && dist >= EIGHTH * 2) { val f = (EIGHTH * 2 - d0) / (dist - d0); run = run.copy(quarter = at(f), quarterMph = (prev.second + f * (kmh - prev.second)) * 0.621371); return stop() }
        // Backing well off ends the run, so ordinary driving afterwards does not stretch it.
        return if (kmh < peak * 0.8 - 5) stop() else null
    }
    var finished: Run? = null; private set
    private fun stop(): Run? { val r = run.takeIf { state == State.RUNNING && it.any }; state = State.MOVING; if (r != null) finished = r; return r }
    companion object { const val MPH60 = 96.56064; const val EIGHTH = 201.168 }
}

/** Decides when a warning should make a sound: out of range for two seconds, then at most every 30 s while it lasts. */
class Alarms {
    private class A(var since: Long? = null, var sounded: Long? = null)
    private val m = HashMap<Any, A>()
    private val lock = Lock()
    fun check(id: Any, out: Boolean, now: Long): Boolean = lock.hold {
        val a = m.getOrPut(id) { A() }
        if (!out) { a.since = null; return@hold false }
        val s = a.since ?: now.also { a.since = it }
        if (now - s < 2000 || a.sounded?.let { now - it < 30_000 } == true) return@hold false
        a.sounded = now; true
    }
}
